"""Local JSON bridge: indexed TAR browsing and selected reads, without FUSE."""
import contextlib
import hashlib
import json
import os
from pathlib import Path
import shutil
import stat
import sys

from ratarmountcore.mountsource.factory import open_mount_source


def safe_path(value):
    value = value.replace('\\', '/')
    parts = value.rstrip('/').split('/')
    if (not value or value.startswith('/') or ':' in value
            or any(c in value for c in '\r\n\0')
            or any(p in ('', '.', '..') or p.endswith((' ', '.')) for p in parts)
            or any(p.split('.')[0].upper() in {'CON', 'PRN', 'AUX', 'NUL',
                *(f'COM{i}' for i in range(1, 10)), *(f'LPT{i}' for i in range(1, 10))} for p in parts)):
        raise ValueError('Unsafe archive path: ' + repr(value))
    return '/'.join(parts)


def catalog(source):
    rows = []
    pending = ['/']
    while pending:
        directory = pending.pop()
        children = source.list(directory)
        if children is None:
            continue
        for name in children:
            path = safe_path(directory.lstrip('/') + name)
            info = children[name] if isinstance(children, dict) else source.lookup('/' + path)
            if info is None:
                raise ValueError('Missing archive entry')
            is_dir = stat.S_ISDIR(info.mode)
            link = bool(info.linkname) or not (is_dir or stat.S_ISREG(info.mode))
            rows.append(dict(path=path, directory=is_dir, size=info.size, encrypted=False, link=link))
            if len(rows) > 100000:
                raise ValueError('Archive has more than 100,000 entries')
            if is_dir and not link:
                pending.append('/' + path + '/')
    return rows


def main(request):
    archive = Path(request['archive']).resolve(strict=True)
    info = archive.stat()
    identity = f'{archive}\0{info.st_size}\0{info.st_mtime_ns}'
    cache = Path(request['cache'])
    cache.mkdir(parents=True, exist_ok=True)
    index = cache / (hashlib.sha256(identity.encode('utf-8')).hexdigest() + '.sqlite')
    # Upstream diagnostics must not contaminate the protocol stream.
    with contextlib.redirect_stdout(sys.stderr), open_mount_source(
            str(archive), recursive=False, indexFilePath=str(index), writeIndex=True,
            parallelization=1, printDebug=0) as source:
        rows = catalog(source)
        if request['operation'] == 'list':
            return rows
        if request['operation'] != 'extract':
            raise ValueError('Unknown operation')
        selected = [safe_path(p) for p in request['selected']]
        if not selected:
            raise ValueError('Empty selection')
        by_path = {row['path']: row for row in rows}
        if any(p not in by_path for p in selected):
            raise ValueError('Selection no longer exists')
        chosen = [r for r in rows if any(r['path'] == p or (by_path[p]['directory']
            and r['path'].startswith(p + '/')) for p in selected)]
        if any(r['link'] for r in chosen):
            raise ValueError('Links and special files cannot be extracted')
        output = Path(request['output']).resolve(strict=True)
        if any(output.iterdir()):
            raise ValueError('Output must be a fresh empty directory')
        for row in chosen:
            target = output.joinpath(*row['path'].split('/'))
            if row['directory']:
                target.mkdir(parents=True, exist_ok=True)
                continue
            target.parent.mkdir(parents=True, exist_ok=True)
            with source.open(source.lookup('/' + row['path'])) as stream, target.open('xb') as destination:
                shutil.copyfileobj(stream, destination, 1024 * 1024)
            if target.stat().st_size != row['size']:
                raise IOError('Truncated archive entry')
        return str(output)


if __name__ == '__main__':
    try:
        request = json.loads(sys.stdin.buffer.readline(4 * 1024 * 1024))
        result = main(request)
        print(json.dumps({'ok': result}, ensure_ascii=True))
    except Exception as error:
        print(json.dumps({'error': str(error)}, ensure_ascii=True))
        sys.exit(1)
