"""Run an existing synthetic Instrumentation scenario on a disposable emulator only."""
from pathlib import Path
import argparse, json, os, re, shutil, subprocess, sys

ROOT = Path(__file__).resolve().parents[1]
SCENARIOS = {
    'browser': ('com.forgemind.app.screenshotqa', 'com.forgemind.app.BrowserScreenshotTests'),
    'voice': ('com.forgemind.app.voiceqa', 'com.forgemind.app.VoiceStreamingDeviceTests'),
    'inline': ('com.forgemind.app.inlineqa', 'androidx.test.runner.AndroidJUnitRunner'),
}

def accepted_output(scenario, text):
    # `adb am instrument` can exit zero even when Instrumentation reports a failure.
    if 'INSTRUMENTATION_FAILED' in text or 'INSTRUMENTATION_ABORTED' in text:
        return False
    if not re.search(r'^INSTRUMENTATION_CODE:\s*-1\s*$', text, re.M):
        return False
    if scenario == 'browser':
        return bool(re.search(r'^INSTRUMENTATION_RESULT: result=PASS\s*$', text, re.M))
    if scenario == 'voice':
        return 'VOICE_STREAMING_PASS' in text and 'VOICE_STREAMING_FAIL' not in text
    if scenario == 'inline':
        return (bool(re.search(r'\bOK \(4 tests\)', text))
                and 'FAILURES!!!' not in text
                and not re.search(r'^INSTRUMENTATION_STATUS_CODE:\s*-[1234]\s*$', text, re.M))
    return False

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--scenario', required=True, choices=SCENARIOS)
    parser.add_argument('--serial', default='emulator-5554')
    args = parser.parse_args()
    if not re.fullmatch(r'emulator-\d+', args.serial):
        raise RuntimeError('Only a disposable emulator serial is accepted.')
    sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
    adb = str(Path(sdk) / 'platform-tools' / ('adb.exe' if os.name == 'nt' else 'adb')) if sdk else shutil.which('adb')
    if not adb:
        raise RuntimeError('Android SDK adb was not found.')
    def run(*command, timeout=120):
        return subprocess.run([adb, '-s', args.serial, *command], capture_output=True, text=True, timeout=timeout, check=True).stdout
    if run('shell', 'getprop', 'ro.kernel.qemu').strip() != '1':
        raise RuntimeError('Refusing to run scenarios on a physical device.')
    if run('shell', 'getprop', 'ro.hardware').strip() not in {'ranchu', 'goldfish'}:
        raise RuntimeError('Unsupported emulator hardware.')
    package, runner = SCENARIOS[args.scenario]
    app = ROOT / 'app/build/outputs/apk/debug/app-debug.apk'
    test = ROOT / 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'
    if not app.is_file() or not test.is_file():
        raise RuntimeError('Build the isolated app and androidTest APK first.')
    # All package IDs are fixed QA IDs. No uninstall, data clear, owner profile or volume change.
    run('install', '-r', str(app))
    run('install', '-r', str(test))
    selection = ['-e', 'class', 'com.forgemind.app.InlineCollapseUiTests'] if args.scenario == 'inline' else []
    text = run('shell', 'am', 'instrument', '-w', '-r', *selection, package + '.test/' + runner, timeout=240)
    ok = accepted_output(args.scenario, text)
    out = ROOT / 'ci/output/android'
    out.mkdir(parents=True, exist_ok=True)
    # Synthetic test output is private to the fresh CI emulator, never the owner's phone.
    (out / (args.scenario + '.txt')).write_text(text, encoding='utf-8')
    (out / (args.scenario + '.json')).write_text(json.dumps({'scenario': args.scenario, 'passed': ok, 'emulator_only': True}), encoding='utf-8')
    if not ok:
        raise RuntimeError('Instrumentation did not report a successful scenario result.')
    print(args.scenario + ': Instrumentation PASS')

if __name__ == '__main__':
    main()
