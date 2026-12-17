from pathlib import Path
import concurrent.futures, hashlib, json, sys, urllib.request
sys.stdout.reconfigure(encoding='utf-8')
workspace=Path(__file__).resolve().parent.parent
root=workspace/'缓存/组件研究';downloads=workspace/'缓存/下载组件';downloads.mkdir(exist_ok=True)
jobs=[
('https://raw.githubusercontent.com/peazip/PeaZip/sources/README.md',root/'PeaZip-README.md'),
('https://raw.githubusercontent.com/peazip/PeaZip/sources/peazip-sources/res/bin/readme-bin.txt',root/'PeaZip-bin.txt'),
('https://raw.githubusercontent.com/cenglin123/SteganographierGUI/main/Steganographier.py',root/'Steganographier.py'),
('https://raw.githubusercontent.com/cenglin123/SteganographierGUI/main/scripts/test-mp4-free-atom-format.py',root/'test-mp4-free-atom-format.py'),
('https://raw.githubusercontent.com/cenglin123/SteganographierGUI/main/README.md',root/'Steganographier-README.md'),
('https://raw.githubusercontent.com/rippod/apate/main/README.md',root/'Apate-README.md')]
for repo,name in [('PeaZip','peazip_portable-11.5.0.WIN64.zip'),('PeaZip','peazip-11.5.0.src.zip'),('PeaZip','SHA256.txt'),('7-Zip-zstd','7z26.05-zstd-x64.exe')]:
    data=json.loads((root/(repo+'.json')).read_text(encoding='utf-8'))
    asset=next(asset for asset in data['release']['assets'] if asset['name']==name)
    jobs.append((asset['browser_download_url'],downloads/name))
def download(job):
    url,target=job
    if not target.is_file():
        request=urllib.request.Request(url,headers={'User-Agent':'wushiZIP-development'})
        with urllib.request.urlopen(request,timeout=60) as response,target.open('wb') as output:
            while True:
                block=response.read(1024*1024)
                if not block:break
                output.write(block)
    with target.open('rb') as stream:digest=hashlib.file_digest(stream,'sha256').hexdigest()
    return {'path':str(target.relative_to(workspace)),'size':target.stat().st_size,'sha256':digest}
with concurrent.futures.ThreadPoolExecutor(max_workers=5) as pool:
    results=list(pool.map(download,jobs))
(root/'下载报告.json').write_text(json.dumps(results,ensure_ascii=False,indent=2),encoding='utf-8')
for result in results:print(json.dumps(result,ensure_ascii=False))
