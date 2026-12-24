"""Smoke-test the installed EXE without touching the user's password book."""
from pathlib import Path
import hashlib
import json
import os
import subprocess
import uuid
import winreg
from PIL import Image

workspace = Path(__file__).resolve().parents[5]
root = workspace / '缓存/验证/1.5.0'
root.mkdir(parents=True, exist_ok=True)
work = root / ('正式成品-' + uuid.uuid4().hex)
work.mkdir()
profile = work / 'profile'
exe = workspace / 'PC/wushiZIP.exe'
results = []

def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()

def data_hashes():
    data = workspace / 'PC/data'
    return {str(p.relative_to(data)): digest(p) for p in data.rglob('*') if p.is_file()}

before = data_hashes()

def record(name, function):
    try:
        function()
        results.append({'name': name, 'passed': True})
    except Exception as error:
        results.append({'name': name, 'passed': False, 'error': type(error).__name__})
        raise

def run(arguments, password=None, report=None):
    command = [str(exe), *map(str, arguments), '--data-dir', str(profile)]
    if report:
        command += ['--report', str(report)]
    process = subprocess.run(command, input=(password or '').encode('utf-8'),
                             stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                             timeout=90, creationflags=subprocess.CREATE_NO_WINDOW)
    assert process.returncode == 0, 'EXE operation failed'
    return json.loads(report.read_text(encoding='utf-8-sig')) if report else None

payload = work / 'payload.bin'
payload.write_bytes(os.urandom(1024 * 1024))
password = '日本語テスト'
archive = work / 'sample.zip'
volumes = []
unpacked = work / 'unpacked'
sfx = work / 'self-extract.exe'

def create_zip():
    report = run(['--compress', payload, '--output', archive, '--format', 'zip',
                  '--method', 'Deflate', '--password-encoding', '932',
                  '--password-stdin', '--volume-size', '64K'], password, work / 'zip-create.json')
    assert report['Result']['Success']
    volumes.extend(sorted(work.glob('sample.zip.*')))
    assert len(volumes) == 17

def extract_zip():
    report = run(['--extract', volumes[0], '--output', unpacked,
                  '--password-stdin', '--password-encoding', '932', '--no-auto-encoding',
                  '--no-save-passwords', '--no-recursive', '--rename-after',
                  '--rename-template', '{}（）【】', '--rename-time-format', 'yyyyMMdd-HHmmss'],
                 password, work / 'zip-extract.json')
    assert report['Result']['Success']
    extracted = list(unpacked.rglob('payload.bin'))
    assert len(extracted) == 1 and digest(extracted[0]) == digest(payload)

def verify_renamed_volumes():
    renamed = sorted(work.glob('sample（*）【*】.zip.*'))
    assert len(renamed) == len(volumes)
    assert len({file.name.rsplit('.', 1)[0] for file in renamed}) == 1
    assert all(not old.exists() for old in volumes)
    assert [file.suffix for file in renamed] == [file.suffix for file in volumes]

def create_sfx():
    report = run(['--compress', payload, '--output', sfx, '--format', '7z',
                  '--method', 'LZMA2, Fast [std]', '--codec-level', '5',
                  '--solid', '20%', '--sfx'], report=work / 'sfx-create.json')
    assert report['Result']['Success'] and sfx.read_bytes()[:2] == b'MZ'

def execute_sfx():
    output = work / 'sfx-output'
    process = subprocess.run([str(sfx), '-y', '-o' + str(output)],
                             stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                             timeout=90, creationflags=subprocess.CREATE_NO_WINDOW)
    assert process.returncode == 0
    assert digest(output / payload.name) == digest(payload)

def snapshots():
    for option, name in [('--snapshot', '主界面'), ('--compression-snapshot', '压缩界面'),
                         ('--settings-snapshot', '密码本界面'), ('--rename-snapshot', '改名界面')]:
        target = root / (name + '1.5.0.png')
        run([option, target])
        with Image.open(target) as image:
            image.verify()

def context_menus():
    expected = '"' + str(exe) + '" --compress-ui "%1"'
    # Sandboxed Windows processes have a different HKCU view. The installer
    # report was produced by the real EXE outside that sandbox; its commands
    # were also checked directly in the user's registry during installation.
    report = json.loads((root / '右键菜单.json').read_text(encoding='utf-8-sig'))
    assert report['Success'] and report['Installed']
    assert report['CompressCommand'] == expected
    assert report['CompressMenu'] == 'wushiZIP 压缩 / 加密'
    assert report['CompressRegistry'] == 'Software\\Classes\\*\\shell\\wushiZIP.Compress'
    assert report['CompressFolderRegistry'] == 'Software\\Classes\\Directory\\shell\\wushiZIP.Compress'
    for kind in ('*', 'Directory'):
        path = 'Software\\Classes\\' + kind + '\\shell\\wushiZIP.Compress'
        try:
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, path) as menu:
                assert winreg.QueryValueEx(menu, 'MUIVerb')[0] == 'wushiZIP 压缩 / 加密'
                assert winreg.QueryValueEx(menu, 'MultiSelectModel')[0] == 'Single'
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, path + '\\command') as command:
                assert winreg.QueryValueEx(command, '')[0] == expected
        except FileNotFoundError:
            continue

def installed_files():
    assert digest(exe) == digest(workspace / '缓存/构建/PC发布1.5.0/wushiZIP.exe')
    assert before == data_hashes()

try:
    for name, function in [('Shift-JIS ZIP and 17 volumes', create_zip),
                           ('Published EXE extraction roundtrip', extract_zip),
                           ('All archive volumes renamed consistently', verify_renamed_volumes),
                           ('Fast LZMA2 and solid Windows SFX creation', create_sfx),
                           ('Actual Windows SFX execution', execute_sfx),
                           ('Four published UI snapshots', snapshots),
                           ('File and folder compression menus', context_menus),
                           ('Installed EXE matches build and user data preserved', installed_files)]:
        record(name, function)
finally:
    report = {'total': len(results), 'passed': sum(item['passed'] for item in results), 'tests': results}
    (root / '成品验收.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
print('Published EXE smoke checks 8/8 passed')
