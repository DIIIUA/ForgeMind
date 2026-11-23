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


if __name__ == '__main__':
    unittest.main()
