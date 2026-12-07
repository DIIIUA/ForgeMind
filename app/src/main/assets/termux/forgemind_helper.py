#!/usr/bin/env python3
"""ForgeMind's loopback helper. Standard library only; owns a separate tmux server.

No Android privileges, shared UID APK, login scripts or existing server sessions.
Wire v1: one authenticated JSON request/reply per socket, with a dedicated raw
socket for each PTY. Stable task IDs make a lost start reply inspectable.
"""
import argparse, base64, fcntl, hashlib, hmac, json, os, pathlib, pty, re
import select, shlex, signal, socket, socketserver, struct, subprocess, sys, termios
import threading, time, uuid

VERSION = '1.0.7'
SCRIPT_PATH = str(pathlib.Path(__file__).resolve())
try:
    SCRIPT_SHA256 = hashlib.sha256(pathlib.Path(__file__).read_bytes()).hexdigest()
except OSError:
    SCRIPT_SHA256 = ''
STARTED_AT_MS = int(time.time() * 1000)
HOME = pathlib.Path(os.environ['HOME']).resolve()
PREFIX = pathlib.Path(os.environ.get('PREFIX', '/data/data/com.termux/files/usr')).resolve()
BASH = str(PREFIX / 'bin/bash')
ROOT = None
OWNER = 'forgemind-helper'
LOCK = threading.RLock()
PTYS = {}
LIMIT = 1048576
# app_process (and therefore rish) needs Android's ART bootstrap environment.
# Inherit only platform runtime paths, never the helper's entire environment.
ANDROID_RUNTIME_ENV = (
    'ANDROID_ROOT', 'ANDROID_DATA', 'ANDROID_STORAGE', 'ANDROID_ART_ROOT',
    'ANDROID_I18N_ROOT', 'ANDROID_TZDATA_ROOT', 'ANDROID_RUNTIME_ROOT',
    'ANDROID_CONSCRYPT_ROOT', 'ANDROID_ADBD_ROOT', 'BOOTCLASSPATH',
    'DEX2OATBOOTCLASSPATH', 'SYSTEMSERVERCLASSPATH', 'STANDALONE_SYSTEMSERVER_JARS',
    'EXTERNAL_STORAGE', 'ASEC_MOUNTPOINT',
)

def user_shell():
    custom = HOME / '.termux/shell'
    try:
        if custom.exists():
            resolved = custom.resolve()
            if resolved.is_file() and os.access(resolved, os.X_OK):
                return str(resolved)
    except OSError:
        pass
    return BASH

def atomic(path, value):
    temp = path.with_suffix(path.suffix + '.tmp')
    temp.write_text(json.dumps(value), encoding='utf-8')
    os.chmod(temp, 0o600)
    os.replace(temp, path)

def env(extra=None):
    path_parts = [str(HOME / '.local/bin'), str(HOME / 'bin'), str(PREFIX / 'bin'), '/system/bin', '/system/xbin']
    result = {key: os.environ[key] for key in ANDROID_RUNTIME_ENV if key in os.environ}
    result.update(HOME=str(HOME), PREFIX=str(PREFIX), PATH=':'.join(path_parts),
                  SHELL=user_shell(), TERM='xterm-256color', LANG='C.UTF-8', TMPDIR=str(PREFIX/'tmp'))
    for key, value in (extra or {}).items():
        if not re.fullmatch(r'[A-Za-z_][A-Za-z0-9_]*', key) or key in ('BASH_ENV','ENV','HOME','PREFIX','PATH','TMUX','TMUX_PANE') or key.startswith('LD_'):
            raise ValueError('Unsupported environment variable')
        if not isinstance(value,str) or '\0' in value: raise ValueError('Invalid environment value')
        result[key] = value
    return result

def interactive_shell_command():
    shell = user_shell()
    base = os.path.basename(shell)
    if base == 'fish':
        return shlex.quote(shell) + ' -C ' + shlex.quote('cd ' + shlex.quote(str(HOME)))
    if base == 'bash':
        rc_file = ROOT / 'interactive_bashrc.sh'
        rc_file.write_text('if [ -f "$HOME/.bashrc" ]; then . "$HOME/.bashrc"; fi\ncd "$HOME" 2>/dev/null || true\n', encoding='utf-8')
        os.chmod(rc_file, 0o600)
        return shlex.quote(shell) + ' --init-file ' + shlex.quote(str(rc_file)) + ' -i'
    return shlex.quote(shell)

def tmux(*args, check=True):
    command = [str(PREFIX/'bin/tmux'), '-L', SOCKET_NAME, '-f', '/dev/null', *args]
    result = subprocess.run(command, env=env(), cwd=HOME, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=8)
    if check and result.returncode: raise RuntimeError(result.stderr.decode(errors='replace')[:500])
    return result.returncode, result.stdout.decode(errors='replace').strip()

def sessions():
    rc, text = tmux('list-sessions','-F','#{session_id}\t#{session_name}\t#{@forgemind-owner}\t#{@forgemind-number}\t#{@forgemind-keep}',check=False)
    if rc: return []
    rows=[]
    for line in text.splitlines():
        p=line.split('\t')
        if len(p)==5 and p[2]==OWNER and re.fullmatch(r'forgemind-[a-f0-9-]{36}',p[1]):
            rows.append(dict(id=p[0], name=p[1], number=int(p[3]), keep=p[4]=='1'))
    return sorted(rows,key=lambda x:x['number'])

def owned(req):
    return next((s for s in sessions() if s['id']==req.get('id') and s['name']==req.get('name')),None) or fail('Session ownership changed')

def fail(message): raise ValueError(message)

def make_session(name,number=0,interactive=True):
    if interactive:
        shell_cmd = (
            'export ' + ' '.join(k + '=' + shlex.quote(v) for k, v in env().items()) +
            '; cd ' + shlex.quote(str(HOME)) +
            '; exec ' + interactive_shell_command()
        )
        start_cmd = BASH + ' --noprofile --norc -c ' + shlex.quote(shell_cmd)
    else:
        start_cmd = BASH + ' --noprofile --norc'
    tmux('new-session','-d','-s',name,'-n','shell','-x','120','-y','32','-c',str(HOME),start_cmd,
         ';','set-option','-t','='+name+':','@forgemind-owner',OWNER,
         ';','set-option','-t','='+name+':','@forgemind-number',str(number),
         ';','set-option','-t','='+name+':','@forgemind-keep','0',
         ';','set-option','-t','='+name+':','detach-on-destroy','on')

def agent():
    rc,_=tmux('has-session','-t','='+AGENT,check=False)
    if rc: make_session(AGENT, interactive=False)
    _,value=tmux('display-message','-p','-t','='+AGENT+':','#{@forgemind-owner}')
    if value != OWNER: fail('Agent session ownership changed')
    return AGENT

def session_action(req):
    action=req['action']
    with LOCK:
        if action=='list': return {'sessions':sessions()}
        if action=='agent': return {'name':agent()}
        if action=='create':
            current=sessions()
            number=max([s['number'] for s in current],default=1)+1
            name='forgemind-'+str(uuid.uuid4()); make_session(name,number)
            return next(s for s in sessions() if s['name']==name)
        old=owned(req) if req.get('name')!=AGENT else {'name':agent(),'id':AGENT,'keep':True}
        if old['name']==AGENT and action!='select-shell': fail('The agent session is managed by tracked tasks')
        if action=='replace':
            fresh=session_action({'action':'create'})
            if not old['keep']: tmux('kill-session','-t',old['id'])
            return fresh
        if action=='close': tmux('kill-session','-t',old['id']); return {}
        if action=='keep':
            tmux('set-option','-t',old['id']+':','@forgemind-keep','1' if req.get('keep') else '0')
            return dict(old,keep=bool(req.get('keep')))
        if action=='select-shell': tmux('select-window','-t','='+old['name']+':^'); return {}
        fail('Unsupported session action')

def _check_protected_write(resolved):
    if resolved==ROOT or ROOT in resolved.parents: fail('Helper private state is protected')
    if resolved in (pathlib.Path('/'),HOME,PREFIX) or resolved in ROOT.parents: fail('Protected directory')
    for item in ('bin','lib','libexec','etc'):
        protected=PREFIX/item
        if resolved==protected or protected in resolved.parents or resolved in protected.parents: fail('Protected Termux installation')

def path(value,write=False):
    if not isinstance(value,str) or '\0' in value: fail('Invalid path')
    candidate=pathlib.Path(os.path.expanduser(value))
    if not candidate.is_absolute(): candidate=HOME/candidate
    resolved=candidate.resolve()
    if resolved==ROOT or ROOT in resolved.parents: fail('Helper private state is protected')
    if write: _check_protected_write(resolved)
    return resolved

def lexical_delete_path(value):
    if not isinstance(value,str) or '\0' in value: fail('Invalid path')
    candidate=pathlib.Path(os.path.expanduser(value))
    if not candidate.is_absolute(): candidate=HOME/candidate
    if candidate.is_symlink():
        parent_resolved=candidate.parent.resolve()
        link_path=parent_resolved/candidate.name
        _check_protected_write(link_path)
        return link_path, True
    return path(value, True), False

def stat(p):
    exists=p.exists()
    data=p.stat() if exists else None
    return dict(name=p.name,path=str(p),exists=exists,directory=p.is_dir(),size=data.st_size if data else 0,modified=int(data.st_mtime*1000) if data else 0)

def files(req):
    action=req['action']
    if action=='delete':
        if not req.get('userConfirmed'): fail('Deletion requires explicit user confirmation')
        p, is_link = lexical_delete_path(req['path'])
        # Never recursively follow symlinks into protected or external target directories.
        if is_link or not p.is_dir():
            p.unlink()
        else:
            import shutil
            shutil.rmtree(p)
        return {}
    p=path(req['path'],action in ('mkdir','move','write'))
    if action=='stat': return stat(p)
    if action=='list':
        def _safe_is_dir(entry):
            try: return entry.is_dir()
            except OSError: return False
        def _safe_resolved_is_root(entry):
            try: return entry.resolve()==ROOT
            except OSError: return False
        def _safe_stat(entry):
            try: return stat(entry)
            except OSError:
                return dict(name=entry.name,path=str(entry),exists=False,directory=False,size=0,modified=0)
        items=sorted(p.iterdir(),key=lambda x:(not _safe_is_dir(x),x.name.lower()))
        start=max(0,int(req.get('offset',0))); end=start+200
        return dict(entries=[_safe_stat(i) for i in items[start:end] if not _safe_resolved_is_root(i)],nextOffset=end if end<len(items) else -1)
    if action=='mkdir': p.mkdir(parents=True,exist_ok=True); return {}
    if action=='move':
        target=path(req['destination'],True)
        if target.exists() or p in target.parents: fail('Destination exists or is inside source')
        target.parent.mkdir(parents=True,exist_ok=True); p.rename(target); return {}
    if action=='write':
        data=base64.b64decode(req['data'],validate=True)
        if len(data)>LIMIT: fail('Write chunk exceeds limit')
        p.parent.mkdir(parents=True,exist_ok=True)
        with p.open('wb' if int(req.get('offset',0))==0 else 'r+b') as output:
            output.seek(int(req.get('offset',0))); output.write(data); output.flush()
        return {'written':len(data)}
    fail('Unsupported file action')

def task_dir(identifier):
    if str(uuid.UUID(identifier))!=identifier: fail('Invalid task ID')
    return ROOT/'tasks'/identifier

def pane_owned(folder,identifier):
    pane_file=folder/'pane'
    if not pane_file.exists(): return None
    pane=pane_file.read_text().strip()
    if not re.fullmatch(r'%[0-9]+',pane): return None
    rc,text=tmux('display-message','-p','-t',pane,'#{session_name}\t#{@forgemind-owner}\t#{@forgemind-task}\t#{pane_dead}',check=False)
    return (pane,text.endswith('\t0')) if rc==0 and text.startswith(AGENT+'\t'+OWNER+'\t'+identifier+'\t') else None

def _trailing_incomplete_utf8_len(data):
    """Return number of trailing bytes (0..3) that form an incomplete UTF-8 sequence."""
    n = len(data)
    if n == 0:
        return 0
    # Walk back at most 3 bytes to locate the start of the final codepoint.
    start = max(0, n - 4)
    lead_idx = n - 1
    while lead_idx >= start and (data[lead_idx] & 0xC0) == 0x80:
        lead_idx -= 1
    if lead_idx < start:
        return 0
    lead = data[lead_idx]
    if lead < 0x80:
        expected = 1
    elif 0xC2 <= lead <= 0xDF:
        expected = 2
    elif 0xE0 <= lead <= 0xEF:
        expected = 3
    elif 0xF0 <= lead <= 0xF4:
        expected = 4
    else:
        return 0
    actual = n - lead_idx
    return actual if actual < expected else 0

def _append_event_chunk(ev_fd, max_bytes, stream_name, text):
    if ev_fd is None or not text:
        return
    try:
        if os.fstat(ev_fd).st_size >= max_bytes:
            return
    except OSError:
        return
    # Split large text into small pieces so each JSONL line stays well under PIPE_BUF (4096 bytes)
    # and concurrent stdout/stderr O_APPEND writes remain atomic at the OS level.
    now_ms = int(time.time() * 1000)
    step = 800
    for i in range(0, len(text), step):
        piece = text[i:i + step]
        line = (json.dumps({'t': now_ms, 's': stream_name, 'd': piece}, ensure_ascii=False, separators=(',', ':')) + '\n').encode('utf-8')
        try:
            os.write(ev_fd, line)
        except OSError:
            break

def _flush_utf8_stream_event(ev_fd, max_bytes, stream_name, part, carry_box, ev_lock=None):
    if ev_fd is None or not part:
        return
    combined = carry_box[0] + part
    incomplete = _trailing_incomplete_utf8_len(combined)
    if incomplete > 0:
        ready = combined[:-incomplete]
        carry_box[0] = combined[-incomplete:]
    else:
        ready = combined
        carry_box[0] = b''
    if ready:
        text = ready.decode('utf-8', errors='replace')
        if ev_lock is not None:
            with ev_lock:
                _append_event_chunk(ev_fd, max_bytes, stream_name, text)
        else:
            _append_event_chunk(ev_fd, max_bytes, stream_name, text)

def _write_all_fd(fd, data):
    mv = memoryview(data)
    while mv:
        try:
            n = os.write(fd, mv)
            if n <= 0:
                break
            mv = mv[n:]
        except OSError:
            break

def run_task(folder_path, max_bytes, argv=None, cwd=None, child_env=None, mirror=True):
    """Single-process task runner multiplexing stdout and stderr before launching command.sh.

    Eliminates bash process-substitution startup races between independent stdout/stderr readers
    so events.jsonl preserves true inter-stream chronological arrival order (e.g. stdout A, sleep,
    stderr B -> [A, B]) and cleanly propagates SIGINT/SIGTERM to the child process group.
    """
    folder = pathlib.Path(folder_path)
    max_cap = max(0, int(max_bytes))
    if cwd is None or child_env is None or argv is None:
        req = json.loads((folder / 'request.json').read_text(encoding='utf-8'))
        if cwd is None:
            cwd = req['cwd']
        if child_env is None:
            env_file = folder / 'env.json'
            if env_file.exists():
                child_env = json.loads(env_file.read_text(encoding='utf-8'))
            else:
                child_env = env()
        if argv is None:
            argv = [BASH, '--noprofile', '--norc', str(folder / 'command.sh')]
    run_env = dict(child_env)
    for k in ('TMUX', 'TMUX_PANE', 'SHLVL', 'OLDPWD'):
        run_env.pop(k, None)
    run_env.setdefault('PYTHONUNBUFFERED', '1')

    flags = os.O_WRONLY | os.O_CREAT | os.O_TRUNC | getattr(os, 'O_BINARY', 0)
    out_fd = os.open(str(folder / 'stdout'), flags, 0o600)
    err_fd = os.open(str(folder / 'stderr'), flags, 0o600)
    ev_fd = os.open(str(folder / 'events.jsonl'), flags, 0o600)

    proc_ref = [None]
    received_sig = [None]

    def _on_signal(signum, _frame):
        received_sig[0] = signum
        proc = proc_ref[0]
        if proc is not None and proc.poll() is None:
            if hasattr(os, 'killpg'):
                try:
                    os.killpg(proc.pid, signum)
                    return
                except OSError:
                    pass
            try:
                proc.send_signal(signum)
            except OSError:
                pass

    prev_int = None
    prev_term = None
    if threading.current_thread() is threading.main_thread():
        try:
            prev_int = signal.signal(signal.SIGINT, _on_signal)
            prev_term = signal.signal(signal.SIGTERM, _on_signal)
        except (ValueError, OSError):
            pass

    out_r, out_w = os.pipe()
    err_r, err_w = os.pipe()
    rc = 130
    try:
        if received_sig[0] is not None or (folder / 'cancelled').exists():
            rc = 128 + (received_sig[0] or signal.SIGINT)
        else:
            popen_kwargs = dict(cwd=str(cwd), env=run_env, stdout=out_w, stderr=err_w)
            if os.name == 'posix':
                popen_kwargs['start_new_session'] = True
            proc = subprocess.Popen(argv, **popen_kwargs)
            proc_ref[0] = proc
            os.close(out_w); out_w = -1
            os.close(err_w); err_w = -1

            streams = {
                out_r: {'name': 'stdout', 'file_fd': out_fd, 'mirror_fd': 1 if mirror else None, 'remaining': max_cap, 'carry': [b'']},
                err_r: {'name': 'stderr', 'file_fd': err_fd, 'mirror_fd': 2 if mirror else None, 'remaining': max_cap, 'carry': [b'']},
            }

            if os.name == 'posix':
                open_fds = [out_r, err_r]
                while open_fds:
                    try:
                        ready_fds, _, _ = select.select(open_fds, [], [], 0.2)
                    except InterruptedError:
                        continue
                    for rfd in ready_fds:
                        try:
                            chunk = os.read(rfd, 8192)
                        except InterruptedError:
                            continue
                        except OSError:
                            chunk = b''
                        st = streams[rfd]
                        if not chunk:
                            open_fds.remove(rfd)
                            continue
                        if st['mirror_fd'] is not None:
                            _write_all_fd(st['mirror_fd'], chunk)
                        if st['remaining'] > 0:
                            part = chunk[:st['remaining']]
                            _write_all_fd(st['file_fd'], part)
                            st['remaining'] -= len(part)
                            _flush_utf8_stream_event(ev_fd, max_cap, st['name'], part, st['carry'])
                for st in streams.values():
                    if st['carry'][0]:
                        _append_event_chunk(ev_fd, max_cap, st['name'], st['carry'][0].decode('utf-8', errors='replace'))
                        st['carry'][0] = b''
            else:
                # Non-POSIX fallback (e.g. JVM/Python unit tests on Windows where select() only supports sockets).
                ev_lock = threading.Lock()
                def _pump(rfd):
                    st = streams[rfd]
                    while True:
                        try:
                            chunk = os.read(rfd, 8192)
                        except OSError:
                            break
                        if not chunk:
                            break
                        if st['mirror_fd'] is not None:
                            _write_all_fd(st['mirror_fd'], chunk)
                        if st['remaining'] > 0:
                            part = chunk[:st['remaining']]
                            _write_all_fd(st['file_fd'], part)
                            st['remaining'] -= len(part)
                            _flush_utf8_stream_event(ev_fd, max_cap, st['name'], part, st['carry'], ev_lock=ev_lock)
                    if st['carry'][0]:
                        with ev_lock:
                            _append_event_chunk(ev_fd, max_cap, st['name'], st['carry'][0].decode('utf-8', errors='replace'))
                        st['carry'][0] = b''
                t1 = threading.Thread(target=_pump, args=(out_r,), daemon=True)
                t2 = threading.Thread(target=_pump, args=(err_r,), daemon=True)
                t1.start(); t2.start()
                t1.join(); t2.join()

            raw_rc = proc.wait()
            rc = (128 + (-raw_rc)) if raw_rc < 0 else raw_rc
            if ((folder / 'cancelled').exists() or received_sig[0] is not None) and rc == 0:
                rc = 128 + (received_sig[0] or signal.SIGINT)
    finally:
        for fd in (out_w, err_w, out_r, err_r, out_fd, err_fd, ev_fd):
            if fd is not None and fd >= 0:
                try:
                    os.close(fd)
                except OSError:
                    pass
        if prev_int is not None:
            try: signal.signal(signal.SIGINT, prev_int)
            except (ValueError, OSError): pass
        if prev_term is not None:
            try: signal.signal(signal.SIGTERM, prev_term)
            except (ValueError, OSError): pass
        status_tmp = folder / 'status.tmp'
        status_tmp.write_text(str(rc), encoding='utf-8')
        try:
            os.chmod(status_tmp, 0o600)
        except OSError:
            pass
        os.replace(status_tmp, folder / 'status')
    return rc

def tee_limit(out_path, max_bytes, in_fd=0, mirror_fd=1, events_path=None, stream_name=None):
    """Unbuffered tee with byte cap so stdout/stderr appear immediately while a task is RUNNING."""
    flags = os.O_WRONLY | os.O_CREAT | os.O_TRUNC | getattr(os, 'O_BINARY', 0)
    out_fd = os.open(out_path, flags, 0o600)
    ev_fd = None
    if events_path and stream_name:
        ev_flags = os.O_WRONLY | os.O_CREAT | os.O_APPEND | getattr(os, 'O_BINARY', 0)
        try:
            ev_fd = os.open(events_path, ev_flags, 0o600)
        except OSError:
            ev_fd = None
    remaining = max(0, int(max_bytes))
    utf8_carry = b''
    try:
        while True:
            chunk = os.read(in_fd, 8192)
            if not chunk:
                break
            if mirror_fd is not None and mirror_fd >= 0:
                mv = memoryview(chunk)
                while mv:
                    try:
                        n = os.write(mirror_fd, mv)
                        if n <= 0:
                            break
                        mv = mv[n:]
                    except OSError:
                        break
            if remaining > 0:
                part = chunk[:remaining]
                pmv = memoryview(part)
                while pmv:
                    n = os.write(out_fd, pmv)
                    if n <= 0:
                        break
                    pmv = pmv[n:]
                remaining -= len(part)
                if ev_fd is not None and part:
                    combined = utf8_carry + part
                    incomplete = _trailing_incomplete_utf8_len(combined)
                    if incomplete > 0:
                        ready = combined[:-incomplete]
                        utf8_carry = combined[-incomplete:]
                    else:
                        ready = combined
                        utf8_carry = b''
                    if ready:
                        _append_event_chunk(ev_fd, int(max_bytes), stream_name, ready.decode('utf-8', errors='replace'))
        if ev_fd is not None and utf8_carry:
            _append_event_chunk(ev_fd, int(max_bytes), stream_name, utf8_carry.decode('utf-8', errors='replace'))
    finally:
        os.close(out_fd)
        if ev_fd is not None:
            os.close(ev_fd)

def _read_stream_utf8_safe(capture, kind, req_off, is_running):
    """Read stream slice with UTF-8 boundary protection on both leading and trailing edges."""
    st = capture.stat()
    size = st.st_size
    mtime_ms = int(st.st_mtime * 1000)
    warning = None
    if req_off is not None:
        raw_start = max(0, min(int(req_off), size))
        start = raw_start
        with capture.open('rb') as stream:
            if 0 < start < size:
                stream.seek(start)
                peek = stream.read(4)
                shift = 0
                while shift < len(peek) and (peek[shift] & 0xC0) == 0x80:
                    shift += 1
                if shift > 0:
                    start = min(size, raw_start + shift)
                    warning = f"{kind}_offset={raw_start} landed inside a multi-byte UTF-8 sequence; aligned to byte {start}"
            to_read = min(8000, size - start)
            stream.seek(start)
            chunk = stream.read(to_read)
        at_eof = (start + len(chunk)) >= size
        if chunk and (is_running or not at_eof):
            incomplete = _trailing_incomplete_utf8_len(chunk)
            if incomplete > 0 and incomplete < len(chunk):
                chunk = chunk[:-incomplete]
            elif incomplete > 0 and is_running:
                chunk = b''
        next_offset = start + len(chunk)
        truncated = next_offset < size or size >= LIMIT
        return chunk.decode('utf-8', errors='replace'), next_offset, size, mtime_ms, truncated, warning
    else:
        start = max(0, size - 32768)
        with capture.open('rb') as stream:
            stream.seek(start)
            chunk = stream.read()
        if start > 0 and chunk:
            shift = 0
            while shift < min(4, len(chunk)) and (chunk[shift] & 0xC0) == 0x80:
                shift += 1
            if shift > 0:
                chunk = chunk[shift:]
                start += shift
        if chunk and is_running:
            incomplete = _trailing_incomplete_utf8_len(chunk)
            if incomplete > 0:
                chunk = chunk[:-incomplete]
        next_offset = start + len(chunk)
        truncated = size >= LIMIT or start > 0
        return chunk.decode('utf-8', errors='replace'), next_offset, size, mtime_ms, truncated, None

def snapshot(identifier, stdout_offset=None, stderr_offset=None, event_offset=None):
    folder=task_dir(identifier)
    if not (folder/'request.json').exists():
        return dict(id=identifier,state='UNKNOWN',executionState='UNKNOWN',transportState='connected',error='No task record; never replay automatically')
    record=json.loads((folder/'request.json').read_text())
    status=folder/'status'
    code=int(status.read_text()) if status.exists() else None
    owned_pane=None
    if code is None:
        owned_pane=pane_owned(folder,identifier)
        # Sample exit again after the pane probe to avoid racing task completion.
        if status.exists(): code=int(status.read_text())
    cancelled=(folder/'cancelled').exists()
    cancel_signal=None
    if cancelled:
        try:
            raw_cancel=(folder/'cancelled').read_text(encoding='utf-8').strip()
            if raw_cancel in ('SIGINT','SIGTERM','SIGKILL'):
                cancel_signal=raw_cancel
            else:
                cancel_signal='SIGINT'
        except OSError:
            cancel_signal='SIGINT'
    state=('CANCELLED' if cancelled else 'COMPLETED') if code is not None else ('RUNNING' if owned_pane and owned_pane[1] else 'LOST')
    is_running = (state == 'RUNNING')
    # Never report exit code 0 for a cancelled task (0 may reflect signal dispatch or a wrapper).
    process_exit_code = None if (state == 'CANCELLED' and (code is None or code == 0)) else code
    result=dict(
        id=identifier,
        state=state,
        executionState=state,
        transportState='connected',
        cwd=record['cwd'],
        outputTruncated=False,
        cancelled=(state == 'CANCELLED'),
        terminationReason=('owner_cancel' if state == 'CANCELLED' else ('normal_exit' if state == 'COMPLETED' else state.lower()))
    )
    if cancel_signal is not None and state == 'CANCELLED':
        result['terminationSignal'] = cancel_signal
    if process_exit_code is not None:
        result['exitCode'] = process_exit_code
        result['processExitCode'] = process_exit_code
    last_output_at=0
    warnings=[]
    offsets={'stdout':stdout_offset,'stderr':stderr_offset}
    for kind in ('stdout','stderr'):
        capture=folder/kind
        req_off=offsets[kind]
        if capture.exists():
            text, next_off, size, mtime_ms, trunc, warn = _read_stream_utf8_safe(capture, kind, req_off, is_running)
            if size>0 and mtime_ms>last_output_at:
                last_output_at=mtime_ms
            result['outputTruncated'] |= trunc
            result[kind]=text
            result[kind+'Size']=size
            result[kind+'Offset']=next_off
            if warn:
                warnings.append(warn)
        else:
            result[kind]=''
            result[kind+'Size']=0
            result[kind+'Offset']=0
    if warnings:
        result['offsetWarnings'] = warnings
    events_file = folder/'events.jsonl'
    if events_file.exists():
        all_events = []
        try:
            for idx, raw_line in enumerate(events_file.read_text(encoding='utf-8', errors='replace').splitlines(), start=1):
                if not raw_line.strip():
                    continue
                try:
                    ev = json.loads(raw_line)
                    all_events.append(dict(
                        seq=idx,
                        stream=str(ev.get('s', 'stdout')),
                        timeMs=int(ev.get('t', 0)),
                        text=str(ev.get('d', ''))
                    ))
                except Exception:
                    continue
        except OSError:
            all_events = []
        total_events = len(all_events)
        if event_offset is not None:
            ev_start = max(0, min(int(event_offset), total_events))
            page_events = all_events[ev_start:ev_start + 120]
            result['eventOffset'] = ev_start + len(page_events)
        else:
            page_events = all_events[-120:]
            result['eventOffset'] = total_events
        result['events'] = page_events
        result['outputOrder'] = 'chronological'
        result['chronologicalOutput'] = ''.join(e['text'] for e in page_events)[-32768:]
        if all_events and all_events[-1]['timeMs'] > last_output_at:
            last_output_at = all_events[-1]['timeMs']
    else:
        result['outputOrder'] = 'stdout_then_stderr'
    if last_output_at>0:
        result['lastOutputAt']=last_output_at
    return result

def prune_finished_tasks(max_completed=64):
    # Clean up dead remain-on-exit task panes in AGENT and prune oldest completed task folders.
    rc,text=tmux('list-panes','-s','-t','='+AGENT,'-F','#{pane_id}\t#{@forgemind-task}\t#{pane_dead}',check=False)
    if rc==0 and text:
        for line in text.splitlines():
            parts=line.split('\t')
            if len(parts)==3 and parts[1] and parts[2]=='1':
                tmux('kill-pane','-t',parts[0],check=False)
    completed=[]
    for p in (ROOT/'tasks').iterdir():
        if p.is_dir() and (p/'status').exists():
            try: completed.append((p.stat().st_mtime, p))
            except OSError: pass
    if len(completed)>max_completed:
        import shutil
        completed.sort(key=lambda item: item[0], reverse=True)
        for _, old_dir in completed[max_completed:]:
            shutil.rmtree(old_dir, ignore_errors=True)

def tasks(req):
    identifier=req['id']; folder=task_dir(identifier)
    with LOCK:
        if req['action']=='status':
            return snapshot(
                identifier,
                stdout_offset=req.get('stdoutOffset'),
                stderr_offset=req.get('stderrOffset'),
                event_offset=req.get('eventOffset')
            )
        if req['action']=='cancel':
            state=snapshot(identifier)
            if state['state'] in ('COMPLETED','CANCELLED'):
                state['operationOk'] = True
                return state
            pane=pane_owned(folder,identifier)
            if not pane: fail('Cancellation not confirmed: task pane is unavailable')
            (folder/'cancelled').write_text('SIGINT', encoding='utf-8')
            tmux('send-keys','-t',pane[0],'C-c')
            for _ in range(10):
                if (folder/'status').exists(): break
                time.sleep(.05)
            if not (folder/'status').exists():
                if pane_owned(folder,identifier)!=pane: fail('Task ownership changed')
                (folder/'cancelled').write_text('SIGKILL', encoding='utf-8')
                tmux('kill-pane','-t',pane[0]); (folder/'status').write_text('137')
            res=snapshot(identifier)
            res['operationOk'] = True
            return res
        if req['action']!='start': fail('Unsupported task action')
        command=req['command']; cwd=path(req.get('cwd') or str(HOME)); extra=req.get('env') or {}
        if not command.strip() or len(command)>64000 or '\0' in command or not cwd.is_dir(): fail('Invalid command or working directory')
        environment=env(extra)
        fingerprint=hashlib.sha256(json.dumps([command,str(cwd),extra],sort_keys=True).encode()).hexdigest()
        if (folder/'request.json').exists():
            if json.loads((folder/'request.json').read_text())['fingerprint']!=fingerprint: fail('Task ID already used')
            return snapshot(identifier)
        running_count=0
        for p in (ROOT/'tasks').iterdir():
            if p.is_dir() and not (p/'status').exists() and (p/'request.json').exists():
                if snapshot(p.name)['state']=='RUNNING': running_count+=1
        if running_count>=16: fail('Too many active tasks')
        agent()
        prune_finished_tasks()
        folder.mkdir(mode=0o700)
        q=lambda item:shlex.quote(str(folder/item))
        (folder/'command.sh').write_text(command+'\n', encoding='utf-8')
        run_env = dict(environment)
        run_env.setdefault('PYTHONUNBUFFERED', '1')
        atomic(folder/'env.json', run_env)
        py_bin=shlex.quote(sys.executable or str(PREFIX/'bin/python'))
        helper_py=shlex.quote(os.path.abspath(__file__))
        driver='for ((i=0;i<300;i++)); do [[ -f '+q('ready')+' ]] && break; sleep 0.1; done\n'
        driver+='if [[ ! -f '+q('ready')+' ]]; then printf "130" > '+q('status.tmp')+' && mv '+q('status.tmp')+' '+q('status')+'; exit 130; fi\n'
        driver+='exec '+py_bin+' -u '+helper_py+' --run-task '+shlex.quote(str(folder))+' '+str(LIMIT)+'\n'
        (folder/'driver.sh').write_text(driver, encoding='utf-8')
        atomic(folder/'request.json',dict(fingerprint=fingerprint,cwd=str(cwd),created=time.time()))
        window='task-'+identifier
        _,pane=tmux('new-window','-d','-P','-F','#{pane_id}','-t',AGENT+':','-n',window,BASH+' '+q('driver.sh'),
                    ';','set-option','-p','-t',AGENT+':'+window,'@forgemind-task',identifier,
                    ';','set-option','-w','-t',AGENT+':'+window,'remain-on-exit','on')
        (folder/'pane').write_text(pane.splitlines()[0])
        if not pane_owned(folder,identifier): fail('Task dispatch ownership not confirmed')
        (folder/'ready').write_text('ready'); tmux('select-window','-t',pane)
        return snapshot(identifier)

def open_pty(req):
    name=req['name']
    with LOCK:
        for identifier,entry in list(PTYS.items()):
            if len(PTYS)>64 and entry['fd']<0 and entry['process'].poll() is not None: PTYS.pop(identifier,None)
        if name==AGENT: agent()
        elif name not in [s['name'] for s in sessions()]: fail('Session is not owned')
        if len([p for p in PTYS.values() if p['process'].poll() is None])>=16: fail('Too many terminals')
        master,slave=pty.openpty()
        fcntl.ioctl(slave,termios.TIOCSWINSZ,struct.pack('HHHH',24,80,0,0))
        process=subprocess.Popen([str(PREFIX/'bin/tmux'),'-L',SOCKET_NAME,'attach-session','-t','='+name],
                                 stdin=slave,stdout=slave,stderr=slave,env=env(req.get('env')),cwd=HOME,start_new_session=True)
        os.close(slave); identifier=str(uuid.uuid4())
        PTYS[identifier]=dict(process=process,fd=master,streamed=False)
        def expire():
            entry=PTYS.get(identifier)
            if entry and not entry['streamed']: close_pty(identifier)
        timer=threading.Timer(30,expire); timer.daemon=True; timer.start()
        return dict(id=identifier,pid=process.pid)

def close_pty(identifier):
    with LOCK:
        entry=PTYS.get(identifier)
        if not entry: return {}
        if entry['process'].poll() is None:
            entry['process'].terminate()
            try: entry['process'].wait(2)
            except subprocess.TimeoutExpired: entry['process'].kill(); entry['process'].wait()
        if entry['fd']>=0:
            try: os.close(entry['fd'])
            except OSError: pass
            entry['fd']=-1
        return {}

class Handler(socketserver.StreamRequestHandler):
    def handle(self):
        self.replied=False
        self.request.settimeout(12)
        try:
            line=self.rfile.readline(1500000)
            if not line.endswith(b'\n'): fail('Request too large')
            req=json.loads(line)
            if not hmac.compare_digest(str(req.pop('token','')),TOKEN): fail('Unauthorized')
            method=req.pop('method')
            if method=='info': result=dict(protocol=1,version=VERSION,pid=os.getpid(),scriptPath=SCRIPT_PATH,scriptSha256=SCRIPT_SHA256,startedAtMs=STARTED_AT_MS,root=str(ROOT),termuxReady=True,tmuxReady=(PREFIX/'bin/tmux').is_file(),debug=False,uid=os.getuid(),socket=SOCKET_NAME,shell=user_shell())
            elif method=='shutdown':
                self.reply({'stopping': True})
                threading.Thread(target=self.server.shutdown, daemon=True).start()
                return
            elif method=='sessions': result=session_action(req)
            elif method=='files': result=files(req)
            elif method=='tasks': result=tasks(req)
            elif method=='openPty': result=open_pty(req)
            elif method=='resizePty':
                with LOCK:
                    entry=PTYS.get(req['id'])
                    if not entry or entry['fd']<0: fail('PTY closed')
                    fcntl.ioctl(entry['fd'],termios.TIOCSWINSZ,struct.pack('HHHH',max(1,min(500,int(req['rows']))),max(1,min(1000,int(req['columns']))),0,0))
                    # Popen deliberately avoids preexec_fn in this threaded server. The
                    # client has no controlling tty, so notify this owned client explicitly.
                    if entry['process'].poll() is None: entry['process'].send_signal(signal.SIGWINCH)
                result={}
            elif method=='waitForPty':
                with LOCK:
                    entry=PTYS.get(req['id'])
                    if not entry: fail('PTY closed')
                    process=entry['process']
                try: process.wait(min(1,max(0,req.get('timeoutMs',1000)/1000)))
                except subprocess.TimeoutExpired: pass
                result=dict(running=process.poll() is None,exitCode=process.returncode if process.returncode is not None else -1)
            elif method=='closePty': result=close_pty(req['id'])
            elif method=='fileRead':
                with path(req['path']).open('rb') as source:
                    self.reply({}); self.request.settimeout(60)
                    while True:
                        chunk=source.read(65536)
                        if not chunk: break
                        self.wfile.write(chunk)
                return
            elif method=='ptyStream':
                with LOCK:
                    entry=PTYS.get(req['id'])
                    if not entry or entry['fd']<0: fail('PTY closed')
                    if entry['streamed']: fail('PTY already attached')
                    entry['streamed']=True
                    pty_fd=entry['fd']
                self.reply({}); self.request.settimeout(None)
                try:
                    while entry['process'].poll() is None:
                        with LOCK:
                            if entry['fd']<0: break
                        readable,_,_=select.select([self.request,pty_fd],[],[],1)
                        for channel in readable:
                            try:
                                data=self.request.recv(16384) if channel is self.request else os.read(channel,16384)
                            except OSError:
                                return
                            if not data: return
                            if channel is self.request:
                                while data:
                                    try: written=os.write(pty_fd,data)
                                    except OSError: return
                                    data=data[written:]
                            else: self.request.sendall(data)
                except OSError:
                    pass
                finally: close_pty(req['id'])
                return
            else: fail('Unsupported method')
            self.reply(result)
        except (BrokenPipeError,ConnectionResetError): pass
        except Exception as error:
            if not self.replied:
                try: self.wfile.write((json.dumps({'ok':False,'error':str(error)[:500]})+'\n').encode())
                except OSError: pass
    def reply(self,result):
        self.replied=True
        self.wfile.write((json.dumps({'ok':True,'result':result},separators=(',',':'))+'\n').encode())

class Server(socketserver.ThreadingTCPServer):
    allow_reuse_address=True
    daemon_threads=True
    slots=threading.BoundedSemaphore(96)
    def process_request(self,request,address):
        if not self.slots.acquire(False): request.close(); return
        try: super().process_request(request,address)
        except Exception: self.slots.release(); raise
    def process_request_thread(self,request,address):
        try: super().process_request_thread(request,address)
        finally: self.slots.release()

def main():
    if len(sys.argv)>=4 and sys.argv[1]=='--run-task':
        rc = run_task(sys.argv[2], int(sys.argv[3]))
        sys.exit(rc if 0 <= rc <= 255 else 1)
    if len(sys.argv)>=4 and sys.argv[1]=='--tee-limit':
        ev_path = sys.argv[4] if len(sys.argv) >= 6 else None
        stream_name = sys.argv[5] if len(sys.argv) >= 6 else None
        tee_limit(sys.argv[2], int(sys.argv[3]), events_path=ev_path, stream_name=stream_name)
        return
    global ROOT,TOKEN,SOCKET_NAME,AGENT
    parser=argparse.ArgumentParser(); parser.add_argument('--root',required=True); parser.add_argument('--port',type=int,required=True)
    args=parser.parse_args(); ROOT=pathlib.Path(args.root).resolve()
    if not (HOME in ROOT.parents and ROOT.name=='forgemind-helper'): fail('Invalid helper root')
    os.umask(0o077); ROOT.mkdir(parents=True,exist_ok=True); (ROOT/'tasks').mkdir(exist_ok=True)
    lock=(ROOT/'daemon.lock').open('a'); fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
    TOKEN=(ROOT/'token').read_text().strip()
    if not re.fullmatch(r'[a-f0-9]{64}',TOKEN): fail('Invalid token')
    SOCKET_NAME='fm-'+hashlib.sha256(str(ROOT).encode()).hexdigest()[:20]
    meta=ROOT/'identity.json'
    if not meta.exists(): atomic(meta,{'agent':'fm-agent-'+str(uuid.uuid4())})
    AGENT=json.loads(meta.read_text())['agent']
    with Server(('127.0.0.1',args.port),Handler) as server:
        atomic(ROOT/'running.json',dict(pid=os.getpid(),port=server.server_address[1],version=VERSION,scriptSha256=SCRIPT_SHA256,startedAtMs=STARTED_AT_MS,scriptPath=SCRIPT_PATH))
        server.serve_forever(poll_interval=.5)

if __name__=='__main__': main()
