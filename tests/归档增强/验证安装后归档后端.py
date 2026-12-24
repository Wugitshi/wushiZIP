"""Exercise newly installed archive tools using generated files only."""
import argparse
import io
import json
import os
from pathlib import Path
import subprocess
import tarfile
import zipfile

parser = argparse.ArgumentParser()
parser.add_argument('--installed-root', type=Path, required=True)
parser.add_argument('--scratch', type=Path, required=True)
args = parser.parse_args()
installed = args.installed_root.resolve(strict=True)
scratch = args.scratch.resolve()
scratch.mkdir(parents=True, exist_ok=False)
environment = os.environ.copy()
environment['LOCALAPPDATA'] = str(scratch / 'profile')
environment['HATCHZIP_STATE_DIR'] = str(scratch / 'state')
checks = []

def check(condition, name):
    checks.append(dict(name=name, passed=bool(condition)))
    if not condition:
        raise AssertionError(name)
    print('PASS ' + name, flush=True)

def run(command, request=None):
    result = subprocess.run(
        list(map(str, command)), cwd=scratch, env=environment,
        input='' if request is None else json.dumps(request) + '\n',
        capture_output=True, text=True, encoding='utf-8', timeout=60)
    if result.returncode != 0:
        raise RuntimeError(result.stderr + result.stdout)
    return result.stdout

try:
    content = '安装后的中文与日本語'.encode('utf-8')
    archive = scratch / 'original.zip'
    with zipfile.ZipFile(archive, 'w') as output:
        output.writestr('目录/日本語.txt', content)
    run([installed / 'tools/hatchzip/hatchzip.exe', 'extract', archive,
         '-o', scratch / 'extracted', '--keep-archive', '--password=',
         '--keep-free', '16MB', '--yes'])
    check(archive.is_file() and
          (scratch / 'extracted/目录/日本語.txt').read_bytes() == content,
          'Installed HatchZip extracts Unicode file and preserves archive')

    archive = scratch / 'indexed.tar.gz'
    with tarfile.open(archive, 'w:gz') as output:
        for name, data in [('目录/日本語.txt', content), ('unselected.txt', b'other')]:
            entry = tarfile.TarInfo(name)
            entry.size = len(data)
            output.addfile(entry, io.BytesIO(data))
    command = [installed / 'tools/ratarmount/python.exe', '-I', '-X', 'utf8',
               installed / 'tools/ratarmount/ratarmount_bridge.py']
    request = dict(operation='list', archive=str(archive), cache=str(scratch / 'indexes'))
    rows = json.loads(run(command, request))['ok']
    check(any(row['path'] == '目录/日本語.txt' for row in rows),
          'Installed ratarmount Python and native dependencies list compressed TAR')
    output = scratch / 'selected'
    output.mkdir()
    request.update(operation='extract', selected=['目录/日本語.txt'], output=str(output))
    json.loads(run(command, request))['ok']
    check((output / '目录/日本語.txt').read_bytes() == content and
          not (output / 'unselected.txt').exists(),
          'Installed ratarmount bridge reads selected content only')
finally:
    report = dict(passed=sum(item['passed'] for item in checks), total=len(checks),
                  installed_root=str(installed), checks=checks)
    (scratch / 'report.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
