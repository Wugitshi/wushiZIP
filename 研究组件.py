from pathlib import Path
import concurrent.futures, json, urllib.request, sys
sys.stdout.reconfigure(encoding='utf-8')
root=Path(__file__).resolve().parent.parent/'缓存'/'组件研究'
root.mkdir(parents=True,exist_ok=True)
repos=['mcmilk/7-Zip-zstd','peazip/PeaZip','cenglin123/SteganographierGUI','rippod/apate']
def fetch(repo):
    slug=repo.split('/')[-1]
    def get(path):
        request=urllib.request.Request('https://api.github.com/repos/'+repo+path,headers={'User-Agent':'wushiZIP-development','Accept':'application/vnd.github+json'})
        with urllib.request.urlopen(request,timeout=40) as response:return json.load(response)
    result={}
    for name,path in [('repo',''),('release','/releases/latest'),('contents','/contents')]:
        try:result[name]=get(path)
        except Exception as error:result[name]={'error':str(error)}
    if 'default_branch' in result['repo']:
        try:result['tree']=get('/git/trees/'+result['repo']['default_branch']+'?recursive=1')
        except Exception as error:result['tree']={'error':str(error)}
    (root/(slug+'.json')).write_text(json.dumps(result,ensure_ascii=False,indent=2),encoding='utf-8')
    return {'repo':repo,'branch':result['repo'].get('default_branch'),'release':result['release'].get('tag_name'),
        'assets':[{k:asset[k] for k in ['name','size','browser_download_url']} for asset in result['release'].get('assets',[])],
        'files':[entry['path'] for entry in result.get('tree',{}).get('tree',[]) if any(word in entry['path'].lower() for word in ['readme','format','encode','steg','mkv','mp4','archive','help'])][:100]}
with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
    for result in pool.map(fetch,repos):print(json.dumps(result,ensure_ascii=False))
