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
                 isinstance(node, ast.FunctionDef) and node.name in {'fail', 'task_dir', 'snapshot'}]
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


if __name__ == '__main__':
    unittest.main()
