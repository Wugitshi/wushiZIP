from pathlib import Path
import urllib.request,json,hashlib,zipfile,sys,concurrent.futures
sys.stdout.reconfigure(encoding='utf-8')
workspace=Path(__file__).resolve().parent.parent;root=workspace/'缓存/下载组件'
data=json.loads((workspace/'缓存/组件研究/PeaZip.json').read_text(encoding='utf-8'))
def download(name):
    target=root/name;asset=next(item for item in data['release']['assets'] if item['name']==name)
    for url,accept in [(asset['browser_download_url']+'?download=1','application/octet-stream'),(asset['url'],'application/octet-stream')]:
        try:
            request=urllib.request.Request(url,headers={'User-Agent':'wushiZIP-development','Accept':accept})
            with urllib.request.urlopen(request,timeout=45) as response,target.open('wb') as out:
                while True:
                    block=response.read(1048576)
                    if not block:break
                    out.write(block)
            if target.stat().st_size==asset['size'] and zipfile.is_zipfile(target):return name+' OK'
        except Exception as error:message=str(error)
    return name+' FAILED '+message
with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
    for result in pool.map(download,['peazip_portable-11.5.0.WINDOWS.zip','peazip-11.5.0.pack.zip']):print(result)
