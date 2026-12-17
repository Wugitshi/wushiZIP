from pathlib import Path
import urllib.request,concurrent.futures,zipfile,hashlib,json,time
root=Path(__file__).resolve().parent/'android'
downloads=root/'downloads';downloads.mkdir(parents=True,exist_ok=True)
records=json.loads((root.parent/'android-research'/'sdk-packages.json').read_text())
packages=[next(r for r in records if r['path']==p) for p in ('platforms;android-35','build-tools;35.0.1','ndk;26.1.10909125','platform-tools')]
def fetch(record):
    file=downloads/record['url'].split('/')[-1]
    if not file.exists() or file.stat().st_size!=record['size']:
        print('downloading',record['path'],round(record['size']/1048576,1),'MB',flush=True)
        req=urllib.request.Request(record['url'],headers={'User-Agent':'wushiZIP-Android-Builder'})
        with urllib.request.urlopen(req,timeout=120) as response,file.open('wb') as out:
            while data:=response.read(1024*1024):out.write(data)
    if hashlib.sha1(file.read_bytes()).hexdigest()!=record['sha1']:raise RuntimeError('checksum mismatch '+file.name)
    destination=root/'sdk';destination.mkdir(exist_ok=True)
    if not (destination/('.extracted-'+file.stem)).exists():
        with zipfile.ZipFile(file) as z:z.extractall(destination)
        (destination/('.extracted-'+file.stem)).write_text('ok')
    print('ready',record['path'],flush=True)
with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
    for _ in pool.map(fetch,packages):pass
