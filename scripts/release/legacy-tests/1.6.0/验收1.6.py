"""Exercise actual release EXE in an isolated profile, without changing user data."""
from pathlib import Path
import argparse, hashlib, json, os, shutil, struct, subprocess, uuid, zipfile
from PIL import Image

workspace = Path(__file__).resolve().parents[5]
parser = argparse.ArgumentParser()
parser.add_argument('--pc-build-dir', type=Path, required=True)
parser.add_argument('--android-build-dir', type=Path, required=True)
args = parser.parse_args()
exe = args.pc_build_dir / 'wushiZIP.exe'
apk = args.android_build_dir / 'wushiZIP-1.6.0-arm64.apk'
root = workspace / '缓存/验证/1.6.0'
root.mkdir(parents=True, exist_ok=True)
work = root / ('成品-' + uuid.uuid4().hex)
work.mkdir()
profile = work / 'profile'
profile.mkdir()
# Test-only profile explicitly uses plaintext because DPAPI is unavailable in
# this automation logon. Production never silently falls back from DPAPI.
(profile / 'settings.json').write_text(json.dumps({'ProtectPasswordBook': False}), encoding='utf-8')
records = []
def digest(path):
    with path.open('rb') as stream: return hashlib.file_digest(stream, 'sha256').hexdigest()
def data_hashes():
    data = workspace / 'PC/data'
    return {str(p.relative_to(data)): digest(p) for p in data.rglob('*') if p.is_file()}
before = data_hashes()
def check(name, action):
    try:
        detail = action()
        records.append({'name': name, 'passed': True, 'detail': detail})
        print('PASS', name, flush=True)
    except Exception as error:
        records.append({'name': name, 'passed': False, 'error': str(error)})
        print('FAIL', name, error, flush=True)
def run(arguments, password=None, report=None, success=True):
    command = [str(exe), *map(str, arguments), '--data-dir', str(profile)]
    if report: command += ['--report', str(report)]
    result = subprocess.run(command, input=(password or '').encode('utf-8'), stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL, timeout=150, creationflags=subprocess.CREATE_NO_WINDOW)
    assert (result.returncode == 0) == success, f'EXE exit {result.returncode}'
    return json.loads(report.read_text(encoding='utf-8-sig')) if report else None

payload = work / 'payload.bin'
payload.write_bytes(os.urandom(2 * 1024 * 1024 + 71))
password = '日本語中文🔒'
archive = work / 'inner.zip'
def compression_save():
    report = run(['--compress', payload, '--format', 'zip', '--output', archive, '--password-stdin', '--save-password'], password, work / 'zip.json')
    assert report['Result']['Success'] and report['PasswordsAdded'] == 1
    assert any(item.get('Percent') not in (None, 0, 100) for item in report['Log']), 'No real intermediate progress'
    info = run(['--password-book-info'], report=work / 'book-info.json')
    assert info['Count'] == 1
def password_book_decode():
    report = run(['--extract', archive, '--password-book', '--output', work / 'decode'], report=work / 'decode.json')
    assert report['Result']['Success']
    files = list(Path(report['Result']['Output']).rglob(payload.name))
    assert len(files) == 1 and digest(files[0]) == digest(payload)
def wrong_password_keeps_original():
    source = work / 'wrong.zip'
    shutil.copy2(archive, source)
    report = run(['--extract', source, '--password-stdin', '--no-save-passwords', '--delete-original', '--output', work / 'wrong-decode'], 'wrong-password', work / 'wrong.json', success=False)
    assert not report['Result']['Success'] and source.exists()
def nested_cleanup():
    nested = work / 'nested'
    nested.mkdir()
    shutil.copy2(archive, nested / 'inner.zip')
    outer = work / 'outer.7z'
    run(['--compress', nested, '--output', outer, '--format', '7z'], report=work / 'outer-create.json')
    report = run(['--extract', outer, '--password-book', '--final-files-only', '--delete-original', '--output', work / 'final'], report=work / 'final.json')
    assert report['Result']['Success'] and not report['Result'].get('Partial') and not outer.exists()
    output = Path(report['Result']['Output'])
    assert not list(output.rglob('*.zip')) and any(digest(p) == digest(payload) for p in output.rglob(payload.name))
def split_companions():
    parts = work / 'split.zip'
    created = run(['--compress', payload, '--output', parts, '--format', 'zip', '--volume-size', '2M', '--password-stdin'], password, work / 'parts.json')
    volumes = [Path(p) for p in created['Result']['Files']]
    assert len(volumes) == 2
    second = work / 'separate' / volumes[1].name
    second.parent.mkdir()
    volumes[1].rename(second)
    report = run(['--extract', volumes[0], '--companion', second, '--password-book', '--output', work / 'paired'], report=work / 'paired.json')
    assert report['Result']['Success']
    assert any(digest(p) == digest(payload) for p in Path(report['Result']['Output']).rglob(payload.name))
    assert volumes[0].exists() and second.exists()

def encrypted_split_companions():
    folder = work / 'encrypted-parts'
    folder.mkdir()
    sources = [work / 'split.zip.001', work / 'separate/split.zip.002']
    encrypted = [folder / (source.name + '.enc') for source in sources]
    for index, (source, target) in enumerate(zip(sources, encrypted)):
        created = run(['--compress', source, '--format', 'enc', '--output', target, '--password-stdin'],
                      password, work / f'enc-part-{index}.json')
        assert created['Result']['Success']
    unused = folder / 'split.zip.999.enc'
    shutil.copy2(encrypted[1], unused)
    unused_hash = digest(unused)
    report = run(['--extract', encrypted[0], '--companion', encrypted[1], '--companion', unused,
                  '--enc-password-stdin', '--password-book', '--delete-original', '--final-files-only',
                  '--output', work / 'enc-paired'], password, work / 'enc-paired.json')
    assert report['Result']['Success'] and not report['Result'].get('Partial')
    output = Path(report['Result']['Output'])
    assert any(digest(p) == digest(payload) for p in output.rglob(payload.name))
    assert not list(output.rglob('*.001')) and not list(output.rglob('*.zip'))
    assert all(not source.exists() for source in encrypted)
    assert unused.exists() and digest(unused) == unused_hash
    assert all(source.exists() for source in sources)
def snapshots():
    for option, name in [('--snapshot', '主界面'), ('--compression-snapshot', '压缩界面'), ('--settings-snapshot', '密码本')]:
        target = root / (name + '1.6.0.png')
        run([option, target])
        with Image.open(target) as image: image.verify()
def native_apk():
    details = []
    with zipfile.ZipFile(apk) as archive_file:
        for file in sorted((Path(__file__).resolve().parents[4] / 'android/android/project/libs/arm64-v8a').glob('*.so')):
            data = file.read_bytes()
            assert archive_file.read('lib/arm64-v8a/' + file.name) == data
            assert data[:6] == b'ELF' and struct.unpack_from('<HH', data, 16) == (3, 183)
            phoff = struct.unpack_from('<Q', data, 32)[0]
            size, count = struct.unpack_from('<HH', data, 54)
            loads = []
            for index in range(count):
                entry = struct.unpack_from('<IIQQQQQQ', data, phoff + index * size)
                if entry[0] == 1:
                    assert entry[7] >= 16384 and entry[2] % 16384 == entry[3] % 16384
                    loads.append(entry[7])
                if entry[0] == 0x6474e551: assert not entry[1] & 1
            assert loads
            details.append(file.name)
        for density in ['mdpi', 'hdpi', 'xhdpi', 'xxhdpi', 'xxxhdpi']:
            import io
            actual = Image.open(io.BytesIO(archive_file.read(f'res/mipmap-{density}-v4/ic_launcher.png'))).convert('RGBA')
            expected = Image.open(Path(__file__).resolve().parents[1] / f'android/android/project/res/mipmap-{density}/ic_launcher.png').convert('RGBA')
            assert actual.size == expected.size and actual.tobytes() == expected.tobytes()
    return details
def user_data():
    assert before == data_hashes()
    assert exe.read_bytes()[:2] == b'MZ'

try:
    for name, action in [('Compression progress and optional book save', compression_save),
                         ('Book extraction from release EXE', password_book_decode),
                         ('Failed extraction retains original', wrong_password_keeps_original),
                         ('Complete recursive cleanup and source deletion', nested_cleanup),
                         ('Split companion from separate folder', split_companions),
                         ('Double ENC split and only consumed sources deleted', encrypted_split_companions),
                         ('Published UI renders', snapshots),
                         ('Android ARM64 PIE16K and icon bytes', native_apk),
                         ('Original password book remains unchanged', user_data)]:
        check(name, action)
finally:
    report = {'total': len(records), 'passed': sum(item['passed'] for item in records), 'tests': records,
              'artifacts': {'EXE': digest(exe), 'APK': digest(apk)}}
    (root / '发布验收.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
raise SystemExit(0 if report['passed'] == report['total'] else 1)
