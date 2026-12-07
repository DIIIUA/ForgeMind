"""Run with python -m unittest discover -s app/src/test/python (no Android imports)."""
import ast
import os
from pathlib import Path, PurePosixPath
import unittest
from unittest.mock import patch


class TermuxHelperEnvironmentTest(unittest.TestCase):
    def setUp(self):
        source = Path(__file__).resolve().parents[2] / 'main/assets/termux/forgemind_helper.py'
        tree = ast.parse(source.read_text(encoding='utf-8'))
        # Execute the actual environment builder without importing Linux-only PTY modules.
        nodes = [node for node in tree.body if
                 isinstance(node, ast.FunctionDef) and node.name in {'env', 'user_shell'} or
                 isinstance(node, ast.Assign) and any(isinstance(t, ast.Name) and t.id == 'ANDROID_RUNTIME_ENV' for t in node.targets)]
        import re
        self.namespace = dict(os=os, re=re, HOME=PurePosixPath('/termux/home'), PREFIX=PurePosixPath('/termux/usr'), BASH='/termux/usr/bin/bash')
        exec(compile(ast.Module(body=nodes, type_ignores=[]), str(source), 'exec'), self.namespace)
        self.namespace['user_shell'] = lambda: '/termux/usr/bin/bash'

    def test_android_runtime_bootstrap_survives_clean_environment(self):
        runtime = dict(ANDROID_ROOT='/system', ANDROID_DATA='/data',
                       BOOTCLASSPATH='/system/framework/framework.jar',
                       DEX2OATBOOTCLASSPATH='/system/framework/framework.jar',
                       ANDROID_ART_ROOT='/apex/com.android.art')
        with patch.dict(os.environ, runtime, clear=True):
            actual = self.namespace['env']()
        for key, value in runtime.items():
            self.assertEqual(value, actual[key])
        self.assertEqual('/termux/home', actual['HOME'])

    def test_unrelated_credentials_and_loader_hooks_are_not_inherited(self):
        with patch.dict(os.environ, {'PRIVATE_API_KEY': 'fixture-secret', 'LD_PRELOAD': '/untrusted.so',
                                     'BASH_ENV': '/untrusted.sh', 'PATH': '/untrusted'}, clear=True):
            actual = self.namespace['env']()
        self.assertNotIn('PRIVATE_API_KEY', actual)
        self.assertNotIn('LD_PRELOAD', actual)
        self.assertNotIn('BASH_ENV', actual)
        self.assertEqual('/termux/home/.local/bin:/termux/home/bin:/termux/usr/bin:/system/bin:/system/xbin', actual['PATH'])

    def test_explicit_task_environment_still_rejects_loader_overrides(self):
        with self.assertRaises(ValueError):
            self.namespace['env']({'LD_PRELOAD': '/untrusted.so'})
        self.assertEqual('sample', self.namespace['env']({'PROJECT_NAME': 'sample'})['PROJECT_NAME'])

    def test_snapshot_skips_tmux_probe_when_status_file_exists(self):
        import json
        import tempfile
        import uuid
        source = Path(__file__).resolve().parents[2] / 'main/assets/termux/forgemind_helper.py'
        tree = ast.parse(source.read_text(encoding='utf-8'))
        nodes = [node for node in tree.body if
                 isinstance(node, ast.FunctionDef) and node.name in {
                     'fail', 'task_dir', '_trailing_incomplete_utf8_len',
                     '_read_stream_utf8_safe', 'snapshot'
                 }]
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / 'forgemind-helper'
            task_id = str(uuid.uuid4())
            folder = root / 'tasks' / task_id
            folder.mkdir(parents=True)
            (folder / 'request.json').write_text(json.dumps({'cwd': '/tmp'}), encoding='utf-8')
            (folder / 'status').write_text('0', encoding='utf-8')
            (folder / 'stdout').write_bytes(b'done\n')
            probed = []
            ns = dict(
                json=json,
                uuid=uuid,
                ROOT=root,
                LIMIT=262144,
                pane_owned=lambda f, i: probed.append((f, i)),
            )
            exec(compile(ast.Module(body=nodes, type_ignores=[]), str(source), 'exec'), ns)
            res = ns['snapshot'](task_id)
            self.assertEqual('COMPLETED', res['state'])
            self.assertEqual(0, res['exitCode'])
            self.assertEqual('done\n', res['stdout'])
            self.assertEqual([], probed, 'Completed task snapshot must not shell out to tmux')

    def test_lexical_delete_path_detects_symlink_without_resolving_target(self):
        import pathlib
        import tempfile
        source = Path(__file__).resolve().parents[2] / 'main/assets/termux/forgemind_helper.py'
        tree = ast.parse(source.read_text(encoding='utf-8'))
        nodes = [node for node in tree.body if
                 isinstance(node, ast.FunctionDef) and node.name in {
                     'fail', '_check_protected_write', 'path', 'lexical_delete_path', 'files'
                 }]
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp).resolve()
            home = base / 'home'
            prefix = base / 'usr'
            root = home / 'forgemind-helper'
            home.mkdir(parents=True)
            prefix.mkdir(parents=True)
            root.mkdir(parents=True)
            victim_dir = base / 'external_target'
            victim_dir.mkdir()
            victim_file = victim_dir / 'important.txt'
            victim_file.write_text('keep me', encoding='utf-8')
            link = home / 'dir_link'
            try:
                os.symlink(str(victim_dir), str(link), target_is_directory=True)
            except OSError:
                self.skipTest('OS permissions do not allow creating symlinks in test temp dir')
            ns = dict(os=os, pathlib=pathlib, HOME=home, PREFIX=prefix, ROOT=root, LIMIT=262144)
            exec(compile(ast.Module(body=nodes, type_ignores=[]), str(source), 'exec'), ns)
            ns['files']({'action': 'delete', 'path': str(link), 'userConfirmed': True})
            self.assertFalse(link.exists() or link.is_symlink())
            self.assertTrue(victim_file.exists(), 'Deleting symlink must never rmtree target directory')

    def test_handler_guards_error_json_after_raw_stream_reply(self):
        source = (Path(__file__).resolve().parents[2] / 'main/assets/termux/forgemind_helper.py').read_text(encoding='utf-8')
        self.assertIn('self.replied=False', source)
        self.assertIn('if not self.replied:', source)
        self.assertIn('slots=threading.BoundedSemaphore(96)', source)

    def test_driver_uses_unbuffered_tee_limit_not_head(self):
        source = (Path(__file__).resolve().parents[2] / 'main/assets/termux/forgemind_helper.py').read_text(encoding='utf-8')
        self.assertIn('--tee-limit', source)
        self.assertNotIn('head -c 1048576', source)

    def test_tee_limit_streams_live_output_before_eof_and_enforces_cap(self):
        import tempfile
        import threading
        import time
        source = Path(__file__).resolve().parents[2] / 'main/assets/termux/forgemind_helper.py'
        tree = ast.parse(source.read_text(encoding='utf-8'))
        nodes = [node for node in tree.body if isinstance(node, ast.FunctionDef) and node.name == 'tee_limit']
        ns = dict(os=os)
        exec(compile(ast.Module(body=nodes, type_ignores=[]), str(source), 'exec'), ns)

        with tempfile.TemporaryDirectory() as tmp:
            out_path = Path(tmp) / 'stdout'
            in_r, in_w = os.pipe()
            mir_r, mir_w = os.pipe()
            worker = threading.Thread(
                target=ns['tee_limit'],
                args=(str(out_path), 20, in_r, mir_w),
                daemon=True,
            )
            worker.start()
            try:
                # Write a single line while keeping the pipe open (process still RUNNING).
                os.write(in_w, b'PORT=8765\n')
                seen = b''
                deadline = time.time() + 2.0
                while time.time() < deadline:
                    if out_path.exists():
                        seen = out_path.read_bytes()
                        if seen == b'PORT=8765\n':
                            break
                    time.sleep(0.02)
                self.assertEqual(b'PORT=8765\n', seen, 'Live output must flush to disk while writer is still open')

                # Exceed the 20-byte capture cap; writer must not block and mirror receives everything.
                os.write(in_w, b'0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ\n')
            finally:
                os.close(in_w)
                worker.join(timeout=3.0)
                os.close(in_r)
                os.close(mir_w)
            mirrored = b''
            while True:
                chunk = os.read(mir_r, 4096)
                if not chunk:
                    break
                mirrored += chunk
            os.close(mir_r)
            self.assertFalse(worker.is_alive())
            self.assertEqual(20, len(out_path.read_bytes()))
            self.assertEqual(b'PORT=8765\n0123456789', out_path.read_bytes())
            self.assertEqual(b'PORT=8765\n0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ\n', mirrored)

    def test_snapshot_incremental_offsets_and_live_metadata(self):
        import json
        import tempfile
        import uuid
        source = Path(__file__).resolve().parents[2] / 'main/assets/termux/forgemind_helper.py'
        tree = ast.parse(source.read_text(encoding='utf-8'))
        nodes = [node for node in tree.body if
                 isinstance(node, ast.FunctionDef) and node.name in {
                     'fail', 'task_dir', '_trailing_incomplete_utf8_len',
                     '_read_stream_utf8_safe', 'snapshot'
                 }]
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / 'forgemind-helper'
            task_id = str(uuid.uuid4())
            folder = root / 'tasks' / task_id
            folder.mkdir(parents=True)
            (folder / 'request.json').write_text(json.dumps({'cwd': '/tmp'}), encoding='utf-8')
            (folder / 'stdout').write_bytes(b'PORT=8765\n')
            ns = dict(
                json=json,
                uuid=uuid,
                ROOT=root,
                LIMIT=262144,
                pane_owned=lambda f, i: ('%1', True),
            )
            exec(compile(ast.Module(body=nodes, type_ignores=[]), str(source), 'exec'), ns)

            first = ns['snapshot'](task_id, stdout_offset=0, stderr_offset=0)
            self.assertEqual('RUNNING', first['state'])
            self.assertEqual('RUNNING', first['executionState'])
            self.assertEqual('connected', first['transportState'])
            self.assertEqual('PORT=8765\n', first['stdout'])
            self.assertEqual(10, first['stdoutOffset'])
            self.assertEqual(0, first['stderrOffset'])
            self.assertGreater(first['lastOutputAt'], 0)

            with (folder / 'stdout').open('ab') as fh:
                fh.write(b'READY\n')
            with (folder / 'stderr').open('ab') as fh:
                fh.write(b'warn\n')
            second = ns['snapshot'](task_id, stdout_offset=first['stdoutOffset'], stderr_offset=first['stderrOffset'])
            self.assertEqual('READY\n', second['stdout'])
            self.assertEqual(16, second['stdoutOffset'])
            self.assertEqual('warn\n', second['stderr'])
            self.assertEqual(5, second['stderrOffset'])

            # Polling again with no new output yields empty strings and unchanged offsets.
            third = ns['snapshot'](task_id, stdout_offset=second['stdoutOffset'], stderr_offset=second['stderrOffset'])
            self.assertEqual('', third['stdout'])
            self.assertEqual(16, third['stdoutOffset'])
            self.assertEqual('', third['stderr'])
            self.assertEqual(5, third['stderrOffset'])
            self.assertEqual('stdout_then_stderr', third['outputOrder'])

    def test_chronological_events_and_utf8_boundary_safety(self):
        import json
        import tempfile
        import time
        import uuid
        source = Path(__file__).resolve().parents[2] / 'main/assets/termux/forgemind_helper.py'
        tree = ast.parse(source.read_text(encoding='utf-8'))
        nodes = [node for node in tree.body if
                 isinstance(node, ast.FunctionDef) and node.name in {
                     'fail', 'task_dir', '_trailing_incomplete_utf8_len',
                     '_append_event_chunk', 'tee_limit', '_read_stream_utf8_safe', 'snapshot'
                 }]
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / 'forgemind-helper'
            task_id = str(uuid.uuid4())
            folder = root / 'tasks' / task_id
            folder.mkdir(parents=True)
            (folder / 'request.json').write_text(json.dumps({'cwd': '/tmp'}), encoding='utf-8')
            ns = dict(
                os=os,
                json=json,
                time=time,
                uuid=uuid,
                ROOT=root,
                LIMIT=262144,
                pane_owned=lambda f, i: ('%1', True),
            )
            exec(compile(ast.Module(body=nodes, type_ignores=[]), str(source), 'exec'), ns)

            # 1) Interleaved chronological events: stdout A -> stderr ERR -> stdout END
            events_path = str(folder / 'events.jsonl')
            for stream_name, out_name, payload in [
                ('stdout', 'stdout', b'A\n'),
                ('stderr', 'stderr', b'ERR\n'),
                ('stdout', 'stdout', b'END\n'),
            ]:
                r_in, w_in = os.pipe()
                r_m, w_m = os.pipe()
                os.write(w_in, payload)
                os.close(w_in)
                try:
                    ns['tee_limit'](str(folder / out_name), 1024, in_fd=r_in, mirror_fd=w_m,
                                    events_path=events_path, stream_name=stream_name)
                finally:
                    os.close(r_in)
                    os.close(w_m)
                    os.close(r_m)

            snap = ns['snapshot'](task_id)
            self.assertEqual('chronological', snap['outputOrder'])
            self.assertEqual('A\nERR\nEND\n', snap['chronologicalOutput'])
            self.assertEqual([('stdout', 'A\n'), ('stderr', 'ERR\n'), ('stdout', 'END\n')],
                             [(e['stream'], e['text']) for e in snap['events']])
            self.assertEqual(3, snap['eventOffset'])
            # Incremental event polling from cursor returns only new events (none here).
            snap_inc = ns['snapshot'](task_id, event_offset=snap['eventOffset'])
            self.assertEqual([], snap_inc['events'])

            # 2) Mid-UTF-8 byte offset=1 on "Привет 🌍\nEND\n" emits warning and zero U+FFFD.
            utf8_payload = 'Привет 🌍\nEND\n'.encode('utf-8')
            (folder / 'stdout').write_bytes(utf8_payload)
            (folder / 'status').write_text('0', encoding='utf-8')
            misaligned = ns['snapshot'](task_id, stdout_offset=1)
            self.assertNotIn('\ufffd', misaligned['stdout'])
            self.assertTrue(misaligned['stdout'].startswith('ривет 🌍'))
            self.assertTrue(any('stdout_offset=1' in w for w in misaligned.get('offsetWarnings', [])))

            # 3) Live split multi-byte UTF-8 write while RUNNING holds back trailing partial bytes.
            (folder / 'status').unlink()
            emoji = '🌍'.encode('utf-8')  # 4 bytes
            prefix = 'Hi '.encode('utf-8')
            (folder / 'stdout').write_bytes(prefix + emoji[:2])
            part1 = ns['snapshot'](task_id, stdout_offset=0)
            self.assertEqual('RUNNING', part1['state'])
            self.assertEqual('Hi ', part1['stdout'])
            self.assertEqual(len(prefix), part1['stdoutOffset'])
            self.assertNotIn('\ufffd', part1['stdout'])
            with (folder / 'stdout').open('ab') as fh:
                fh.write(emoji[2:] + b'!\n')
            part2 = ns['snapshot'](task_id, stdout_offset=part1['stdoutOffset'])
            self.assertEqual('🌍!\n', part2['stdout'])
            self.assertEqual(len(prefix) + len(emoji) + 2, part2['stdoutOffset'])
            self.assertNotIn('\ufffd', part2['stdout'])

    def test_cancelled_task_never_reports_exit_code_zero(self):
        import json
        import tempfile
        import uuid
        source_path = Path(__file__).resolve().parents[2] / 'main/assets/termux/forgemind_helper.py'
        source_text = source_path.read_text(encoding='utf-8')
        self.assertIn('signal.signal(signal.SIGINT, _on_signal)', source_text)
        self.assertIn('rc = 128 + (received_sig[0] or signal.SIGINT)', source_text)
        tree = ast.parse(source_text)
        nodes = [node for node in tree.body if
                 isinstance(node, ast.FunctionDef) and node.name in {
                     'fail', 'task_dir', '_trailing_incomplete_utf8_len',
                     '_read_stream_utf8_safe', 'snapshot'
                 }]
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / 'forgemind-helper'
            task_id = str(uuid.uuid4())
            folder = root / 'tasks' / task_id
            folder.mkdir(parents=True)
            (folder / 'request.json').write_text(json.dumps({'cwd': '/tmp'}), encoding='utf-8')
            (folder / 'cancelled').write_text('SIGINT', encoding='utf-8')
            # Reproduce Python KeyboardInterrupt exiting with spurious status=0 after cancel:
            # must NOT expose exitCode=0; omit/null processExitCode while keeping CANCELLED metadata.
            (folder / 'status').write_text('0', encoding='utf-8')
            (folder / 'stderr').write_text('KeyboardInterrupt\n', encoding='utf-8')
            ns = dict(
                json=json,
                uuid=uuid,
                ROOT=root,
                LIMIT=262144,
                pane_owned=lambda f, i: None,
            )
            exec(compile(ast.Module(body=nodes, type_ignores=[]), str(source_path), 'exec'), ns)
            snap = ns['snapshot'](task_id)
            self.assertEqual('CANCELLED', snap['state'])
            self.assertNotIn('exitCode', snap)
            self.assertNotIn('processExitCode', snap)
            self.assertTrue(snap['cancelled'])
            self.assertEqual('owner_cancel', snap['terminationReason'])
            self.assertEqual('SIGINT', snap['terminationSignal'])

            # Real non-zero signal exit code (130 / 137) is preserved explicitly.
            (folder / 'status').write_text('130', encoding='utf-8')
            snap_130 = ns['snapshot'](task_id)
            self.assertEqual(130, snap_130['exitCode'])
            self.assertEqual(130, snap_130['processExitCode'])
            self.assertEqual('SIGINT', snap_130['terminationSignal'])

    def test_info_handshake_exposes_live_script_sha256_pid_and_started_at(self):
        source_path = Path(__file__).resolve().parents[2] / 'main/assets/termux/forgemind_helper.py'
        source_text = source_path.read_text(encoding='utf-8')
        self.assertIn("VERSION = '1.0.7'", source_text)
        self.assertIn('SCRIPT_SHA256 = hashlib.sha256', source_text)
        self.assertIn('STARTED_AT_MS = int(time.time() * 1000)', source_text)
        self.assertIn('scriptSha256=SCRIPT_SHA256', source_text)
        self.assertIn('startedAtMs=STARTED_AT_MS', source_text)
        self.assertIn('pid=os.getpid()', source_text)

    def test_run_task_preserves_chronological_stdout_then_stderr_order(self):
        source_path = Path(__file__).resolve().parents[2] / 'main/assets/termux/forgemind_helper.py'
        tree = ast.parse(source_path.read_text(encoding='utf-8'), filename=str(source_path))
        wanted = {
            '_trailing_incomplete_utf8_len',
            '_append_event_chunk',
            '_flush_utf8_stream_event',
            '_write_all_fd',
            'run_task',
            'task_dir',
            '_read_stream_utf8_safe',
            'snapshot',
        }
        nodes = [n for n in tree.body if isinstance(n, ast.FunctionDef) and n.name in wanted]
        import json, select, signal, subprocess, sys, tempfile, threading, time, uuid
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            task_id = str(uuid.uuid4())
            folder = root / 'tasks' / task_id
            folder.mkdir(parents=True)
            (folder / 'request.json').write_text(json.dumps({'cwd': str(root)}), encoding='utf-8')
            ns = dict(
                json=json, os=os, pathlib=Path.mro()[1], select=select, signal=signal,
                subprocess=subprocess, threading=threading, time=time, uuid=uuid,
                ROOT=root, LIMIT=262144, BASH='sh', pane_owned=lambda f, i: None,
            )
            import pathlib as _pathlib
            ns['pathlib'] = _pathlib
            exec(compile(ast.Module(body=nodes, type_ignores=[]), str(source_path), 'exec'), ns)
            script = "import sys, time; print('A'); time.sleep(0.2); print('B', file=sys.stderr)"
            rc = ns['run_task'](
                folder,
                262144,
                argv=[sys.executable, '-c', script],
                cwd=str(root),
                child_env=dict(os.environ),
                mirror=False,
            )
            self.assertEqual(0, rc)
            self.assertEqual('0', (folder / 'status').read_text(encoding='utf-8'))
            snap = ns['snapshot'](task_id)
            self.assertEqual('COMPLETED', snap['state'])
            self.assertEqual('chronological', snap['outputOrder'])
            events = snap['events']
            self.assertGreaterEqual(len(events), 2)
            idx_a = next(i for i, e in enumerate(events) if e['stream'] == 'stdout' and 'A' in e['text'])
            idx_b = next(i for i, e in enumerate(events) if e['stream'] == 'stderr' and 'B' in e['text'])
            self.assertLess(idx_a, idx_b, f'Expected stdout A before stderr B, got events={events}')
            self.assertIn('A', snap['chronologicalOutput'])
            self.assertIn('B', snap['chronologicalOutput'])
            self.assertLess(snap['chronologicalOutput'].index('A'), snap['chronologicalOutput'].index('B'))


if __name__ == '__main__':
    unittest.main()
