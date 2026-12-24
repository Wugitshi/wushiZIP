"""Prepare pinned upstream sources and checksum-verified offline Rust dependencies."""
from pathlib import Path
import argparse, concurrent.futures, hashlib, json, shutil, tarfile, time, tomllib, urllib.request, zipfile

parser=argparse.ArgumentParser()
parser.add_argument('--cache',type=Path,required=True)
args=parser.parse_args()
repo = Path(__file__).resolve().parents[3]
cache = args.cache.resolve()
cache.mkdir(parents=True, exist_ok=True)
provenance = json.loads((repo / 'third-party/hatchzip/upstream.json').read_text(encoding='utf-8'))
upstream = cache / 'upstream-source.zip'
if not upstream.is_file() or hashlib.sha256(upstream.read_bytes()).hexdigest() != provenance['sha256']:
    download = upstream.with_suffix('.partial')
    with urllib.request.urlopen(provenance['url'], timeout=90) as response, download.open('wb') as output:
        shutil.copyfileobj(response, output)
    if hashlib.sha256(download.read_bytes()).hexdigest() != provenance['sha256']:
        download.unlink()
        raise ValueError('Pinned HatchZip source checksum mismatch')
    download.replace(upstream)
if hashlib.sha256(upstream.read_bytes()).hexdigest()!=provenance['sha256']:raise ValueError('Pinned HatchZip source checksum mismatch')
staging=cache/'source'
if not staging.exists():
    with zipfile.ZipFile(upstream) as archive:archive.extractall(cache/'unpack')
    extracted=next((cache/'unpack').iterdir())
    shutil.copytree(extracted,staging)
manifest=staging/'Cargo.toml'
text=manifest.read_text(encoding='utf-8')
start=text.index('members = ');end=text.index('\n',start)
text=text[:start]+'members = ["crates/core", "crates/android"]'+text[end:]
manifest.write_text(text,encoding='utf-8')
addon=Path(__file__).with_name('wushi_salvage.rs')
shutil.copy2(addon,staging/'crates/android/src/wushi_salvage.rs')
lib=staging/'crates/android/src/lib.rs'
text=lib.read_text(encoding='utf-8')
if 'mod wushi_salvage;' not in text:lib.write_text(text+'\nmod wushi_salvage;\n',encoding='utf-8')
# Build scripts run on Windows, so platform guards must use Cargo's target OS.
# This changes platform selection only, not UnRAR or journal implementation.
unrar_build=staging/'vendor/unrar-ng-sys/build.rs'
text=unrar_build.read_text(encoding='utf-8')
text=text.replace('if cfg!(windows) {', 'if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("windows") {')
text=text.replace('if cfg!(target_env = "gnu") {', 'if std::env::var("CARGO_CFG_TARGET_ENV").as_deref() == Ok("gnu") {')
text=text.replace('        #[cfg(windows)]\n        "isnt",', '')
text=text.replace('        #[cfg(windows)]\n        "motw",', '        // Android excludes the Windows Mark of the Web source.')
unrar_build.write_text(text,encoding='utf-8')
packages=tomllib.loads((staging/'Cargo.lock').read_text(encoding='utf-8'))['package']
byname={}
for item in packages:byname.setdefault(item['name'],[]).append(item)
wanted={}
def visit(item):
    key=(item['name'],item['version'])
    if key in wanted:return
    wanted[key]=item
    for dependency in item.get('dependencies',[]):
        parts=dependency.split();matches=byname[parts[0]]
        if len(parts)>1:matches=[candidate for candidate in matches if candidate['version']==parts[1]]
        assert len(matches)==1,dependency
        visit(matches[0])
visit(byname['hatchzip-android'][0])
vendor=cache/'registry';vendor.mkdir(exist_ok=True)
downloads=cache/'downloads';downloads.mkdir(exist_ok=True)
def fetch(item):
    if not item.get('source','').startswith('registry+'):return
    name=item['name']+'-'+item['version'];destination=vendor/name
    if (destination/'.cargo-checksum.json').exists():return
    archive=downloads/(name+'.crate')
    for attempt in range(3):
        try:
            if not archive.exists():
                request=urllib.request.Request('https://static.crates.io/crates/'+item['name']+'/'+name+'.crate',headers={'User-Agent':'wushiZIP-builder'})
                with urllib.request.urlopen(request,timeout=35) as response,archive.open('wb') as output:shutil.copyfileobj(response,output)
            if hashlib.sha256(archive.read_bytes()).hexdigest()!=item['checksum']:
                archive.unlink();raise ValueError('crate checksum mismatch: '+name)
            with tarfile.open(archive) as bundle:bundle.extractall(vendor,filter='data')
            files={path.relative_to(destination).as_posix():hashlib.sha256(path.read_bytes()).hexdigest() for path in destination.rglob('*') if path.is_file()}
            (destination/'.cargo-checksum.json').write_text(json.dumps({'package':item['checksum'],'files':files}),encoding='utf-8')
            return
        except Exception:
            if archive.exists() and not (destination/'.cargo-checksum.json').exists():archive.unlink()
            if attempt==2:raise
            time.sleep(1)
with concurrent.futures.ThreadPoolExecutor(max_workers=8) as executor:
    for index,_ in enumerate(executor.map(fetch,wanted.values()),1):
        if index%25==0:print('Rust dependencies verified',index,'/',len(wanted),flush=True)
config=staging/'.cargo';config.mkdir(exist_ok=True)
(config/'config.toml').write_text('[source.crates-io]\nreplace-with = "verified-vendor"\n[source.verified-vendor]\ndirectory = '+json.dumps(str(vendor))+'\n',encoding='utf-8')
print('SOURCE',staging,flush=True)
