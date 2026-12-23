from pathlib import Path
import importlib.util, struct, tempfile, unittest, zipfile

CI = Path(__file__).resolve().parents[1]
def load(name):
    spec = importlib.util.spec_from_file_location(name, CI / (name + '.py'))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module

release = load('build_signed_release')
android = load('run_android_scenario')

class SigningContracts(unittest.TestCase):
    def test_missing_secrets_fail_before_any_build(self):
        with self.assertRaisesRegex(RuntimeError, 'Missing release secret names:'):
            release.signing_inputs({})
        values = {key: 'synthetic-fixture-' + str(index) for index, key in enumerate(release.SECRET_NAMES)}
        self.assertEqual(values, release.signing_inputs(values))

    def test_java_properties_preserve_unicode_backslash_and_whitespace(self):
        self.assertEqual(r'a\ b\\c\u000a\u00e4\ud83d\ude00\=\:\#\!', release.java_property('a b\\c\nä😀=:#!'))

    def test_release_log_redacts_plain_and_properties_escaped_inputs(self):
        inputs = {'fixture': 'synthetic-ä-value'}
        text = 'KEEP ' + inputs['fixture'] + ' ' + release.java_property(inputs['fixture'])
        self.assertEqual('KEEP [redacted] [redacted]', release.redact(text, inputs))

    def test_full_or_debug_or_wrong_signer_cannot_be_uploaded(self):
        base = "package: name='com.forgemind.app.demo' versionCode='66' versionName='0.2.62-alpha-demo'"
        signature = 'Signer #1 certificate SHA-256 digest: ' + release.EXPECTED_CERT_SHA256.upper()
        self.assertEqual('0.2.62-alpha-demo', release.verify_public_artifact(base, signature))
        for badging in [base.replace('.app.demo', '.app'), base + '\napplication-debuggable']:
            with self.assertRaises(RuntimeError):
                release.verify_public_artifact(badging, signature)
        with self.assertRaises(RuntimeError):
            release.verify_public_artifact(base, signature.replace(release.EXPECTED_CERT_SHA256.upper(), 'f' * 64))

    def test_native_alignment_checks_actual_load_headers(self):
        def elf(alignment):
            data = bytearray(120)
            data[:6] = b'\x7fELF\x02\x01'
            struct.pack_into('<Q', data, 32, 64)
            struct.pack_into('<HH', data, 54, 56, 1)
            struct.pack_into('<IIQQQQQQ', data, 64, 1, 5, 0, 0, 0, 120, 120, alignment)
            return data
        with tempfile.TemporaryDirectory(prefix='fm-ci-elf-') as temporary:
            apk = Path(temporary) / 'fixture.apk'
            for alignment in [16384, 4096]:
                with zipfile.ZipFile(apk, 'w') as archive:
                    archive.writestr('lib/arm64-v8a/test.so', elf(alignment))
                if alignment == 16384:
                    self.assertEqual(1, release.verify_native_alignment(apk))
                else:
                    with self.assertRaises(RuntimeError):
                        release.verify_native_alignment(apk)
            with zipfile.ZipFile(apk, 'w') as archive:
                archive.writestr('lib/arm64-v8a/test.so', b'not an ELF')
            with self.assertRaises(RuntimeError):
                release.verify_native_alignment(apk)

class InstrumentationContracts(unittest.TestCase):
    def test_adb_exit_zero_does_not_substitute_for_success_marker(self):
        self.assertTrue(android.accepted_output('browser', 'INSTRUMENTATION_RESULT: result=PASS\nINSTRUMENTATION_CODE: -1\n'))
        for text in ['INSTRUMENTATION_RESULT: result=FAIL\nINSTRUMENTATION_CODE: 0\n',
                     'INSTRUMENTATION_RESULT: result=PASS\nINSTRUMENTATION_CODE: 0\n',
                     'INSTRUMENTATION_FAILED: fixture\nINSTRUMENTATION_CODE: -1\n']:
            self.assertFalse(android.accepted_output('browser', text))

    def test_voice_requires_finish_and_scenario_marker(self):
        self.assertTrue(android.accepted_output('voice', 'VOICE_STREAMING_PASS\nINSTRUMENTATION_CODE: -1\n'))
        self.assertFalse(android.accepted_output('voice', 'VOICE_STREAMING_PASS\nINSTRUMENTATION_CODE: 0\n'))
        self.assertFalse(android.accepted_output('voice', 'VOICE_STREAMING_FAIL\nINSTRUMENTATION_CODE: -1\n'))

    def test_inline_requires_all_four_ui_tests_and_no_failure_status(self):
        passed = 'INSTRUMENTATION_RESULT: stream=\nOK (4 tests)\nINSTRUMENTATION_CODE: -1\n'
        self.assertTrue(android.accepted_output('inline', passed))
        for failed in [passed.replace('4 tests', '3 tests'),
                       passed.replace('CODE: -1', 'CODE: 0'),
                       'INSTRUMENTATION_STATUS_CODE: -2\n' + passed,
                       'FAILURES!!!\n' + passed]:
            self.assertFalse(android.accepted_output('inline', failed))
        self.assertFalse(android.accepted_output('unknown', passed))

if __name__ == '__main__':
    unittest.main()
