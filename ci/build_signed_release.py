"""Manual CI Demo build; signing secrets stay outside the checkout and are never uploaded."""
from pathlib import Path
import base64, hashlib, os, re, shutil, struct, subprocess, tempfile, zipfile

ROOT = Path(__file__).resolve().parents[1]
SECRET_NAMES = ('FORGEMIND_RELEASE_KEYSTORE_B64', 'FORGEMIND_RELEASE_STORE_PASSWORD',
                'FORGEMIND_RELEASE_KEY_ALIAS', 'FORGEMIND_RELEASE_KEY_PASSWORD')
EXPECTED_CERT_SHA256 = '7ced078e33f7bf877763312f4992608dc183f82df3dfc3c09f288032eeb18ba8'

def signing_inputs(environ):
    missing = [name for name in SECRET_NAMES if not environ.get(name, '').strip()]
    if missing:
        raise RuntimeError('Missing release secret names: ' + ', '.join(missing))
    return {name: environ[name] for name in SECRET_NAMES}

def java_property(value):
    # java.util.Properties.load(InputStream) uses Latin-1, not UTF-8.
    units = value.encode('utf-16-be', errors='surrogatepass')
    out = []
    for at in range(0, len(units), 2):
        code = int.from_bytes(units[at:at + 2], 'big')
        char = chr(code)
        if char in '\\:=#! ':
            out.append('\\' + char)
        elif code < 32 or code > 126:
            out.append('\\u%04x' % code)
        else:
            out.append(char)
    return ''.join(out)

def redact(text, inputs):
    values = sorted(set(inputs.values()) | {java_property(value) for value in inputs.values()}, key=len, reverse=True)
    for value in values:
        if value:
            text = text.replace(value, '[redacted]')
    return text

def verify_native_alignment(apk):
    count = 0
    with zipfile.ZipFile(apk) as archive:
        for name in archive.namelist():
            if not name.endswith('.so'):
                continue
            data = archive.read(name)
            if len(data) < 64 or data[:4] != b'\x7fELF' or data[5] != 1:
                raise RuntimeError('Invalid native ELF format.')
            if data[4] == 2:
                offset = struct.unpack_from('<Q', data, 32)[0]
                size, number = struct.unpack_from('<HH', data, 54)
                fmt = '<IIQQQQQQ'
            elif data[4] == 1:
                offset = struct.unpack_from('<I', data, 28)[0]
                size, number = struct.unpack_from('<HH', data, 42)
                fmt = '<IIIIIIII'
            else:
                raise RuntimeError('Invalid ELF class.')
            if size < struct.calcsize(fmt) or offset + number * size > len(data):
                raise RuntimeError('Invalid ELF program header bounds.')
            aligns = []
            for index in range(number):
                header = struct.unpack_from(fmt, data, offset + index * size)
                if header[0] == 1:
                    aligns.append(header[-1])
            if not aligns or min(aligns) < 16384:
                raise RuntimeError('Native library does not meet the 16 KB alignment requirement.')
            count += 1
    if not count:
        raise RuntimeError('Expected native libraries are missing.')
    return count

def verify_public_artifact(badging, signature):
    package = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging, re.M)
    if not package or package[1] != 'com.forgemind.app.demo' or 'application-debuggable' in badging:
        raise RuntimeError('Only a non-debuggable Demo APK can be uploaded by this workflow.')
    certs = [value.lower() for value in re.findall(r'certificate SHA-256 digest:\s*([a-fA-F0-9]+)', signature)]
    if certs != [EXPECTED_CERT_SHA256]:
        raise RuntimeError('APK signer does not match the official release certificate.')
    return package[3]

def main():
    if os.environ.get('GITHUB_EVENT_NAME') != 'workflow_dispatch' or os.environ.get('GITHUB_REF') != 'refs/heads/main':
        raise RuntimeError('Signing is permitted only for a manual workflow on the main branch.')
    inputs = signing_inputs(os.environ)
    sdk = Path(os.environ.get('ANDROID_HOME') or os.environ['ANDROID_SDK_ROOT'])
    tools = sdk / 'build-tools/36.0.0'
    output = ROOT / 'ci/output/signed-release'
    output.mkdir(parents=True, exist_ok=True)
    # Runner temp is outside checkout/artifact paths. A fresh directory is removed even on failure.
    with tempfile.TemporaryDirectory(prefix='forgemind-signing-', dir=os.environ.get('RUNNER_TEMP')) as temporary:
        private = Path(temporary)
        keystore = private / 'release.jks'
        keystore.write_bytes(base64.b64decode(''.join(inputs[SECRET_NAMES[0]].split()), validate=True))
        keystore.chmod(0o600)
        properties = private / 'release-signing.properties'
        values = {'storeFile': keystore.as_posix(), 'storePassword': inputs[SECRET_NAMES[1]],
                  'keyAlias': inputs[SECRET_NAMES[2]], 'keyPassword': inputs[SECRET_NAMES[3]]}
        properties.write_text(''.join(key + '=' + java_property(value) + '\n' for key, value in values.items()), encoding='ascii')
        properties.chmod(0o600)
        child_env = {key: value for key, value in os.environ.items() if key not in SECRET_NAMES}
        command = [str(ROOT / 'gradlew'), ':app:verifyOwnerReleaseSigning', ':app:assembleRelease', ':app:lintVitalRelease',
                   '-PforgemindDemo=true', '-PplayStoreBuild=false', '-PforgemindSpeechDiagnostics=false',
                   '-PforgemindReleaseSigning=' + str(properties), '--no-daemon', '--no-configuration-cache', '--max-workers=2',
                   '-Dorg.gradle.parallel=false', '-Pkotlin.compiler.execution.strategy=in-process',
                   '-Dorg.gradle.jvmargs=-Xmx3072m -XX:MaxMetaspaceSize=1024m -Dfile.encoding=UTF-8']
        log = private / 'build.log'
        with log.open('wb') as stream:
            result = subprocess.run(command, cwd=ROOT, env=child_env, stdout=stream, stderr=subprocess.STDOUT)
        safe_log = redact(log.read_text(encoding='utf-8', errors='replace'), inputs)
        (output / 'build.log').write_text(safe_log, encoding='utf-8')
        if result.returncode:
            raise RuntimeError('Signed release build failed. Inspect the redacted build log.')
        apk = ROOT / 'app/build/outputs/apk/release/app-release.apk'
        signature = subprocess.check_output([str(tools / 'apksigner'), 'verify', '--verbose', '--print-certs', str(apk)], text=True)
        badging = subprocess.check_output([str(tools / 'aapt'), 'dump', 'badging', str(apk)], text=True)
        version = verify_public_artifact(badging, signature)
        subprocess.run([str(tools / 'zipalign'), '-c', '-P', '16', '4', str(apk)], check=True)
        native_count = verify_native_alignment(apk)
        name = 'ForgeMind-' + re.sub(r'[^a-zA-Z0-9._-]', '_', version) + '.apk'
        target = output / name
        shutil.copy2(apk, target)
        digest = hashlib.sha256(target.read_bytes()).hexdigest()
        (output / (name + '.sha256')).write_text(digest + '  ' + name + '\n', encoding='ascii')
        print('Signed Demo verified: ' + name + '; native libraries=' + str(native_count) + '; sha256=' + digest)

if __name__ == '__main__':
    main()
