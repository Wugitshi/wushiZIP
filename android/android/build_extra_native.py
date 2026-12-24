from pathlib import Path
import concurrent.futures,json,subprocess,urllib.request,zipfile,sys
sys.stdout.reconfigure(encoding='utf-8')
root=Path(__file__).resolve().parent
workspace=root.parents[2]
third=root.parents[1]/'third-party'
cache=workspace/'缓存/构建/安卓额外后端';cache.mkdir(parents=True,exist_ok=True)
downloads=workspace/'缓存/下载组件'
for name in ['lpaq8','zpaq715']:
    file=downloads/(name+'.zip')
    try:
        if not file.is_file():
            with urllib.request.urlopen(urllib.request.Request('https://mattmahoney.net/dc/'+name+'.zip',headers={'User-Agent':'wushiZIP-development'}),timeout=30) as source,file.open('wb') as output:output.write(source.read())
        with zipfile.ZipFile(file) as zipped:
            target=third/name;target.mkdir(exist_ok=True)
            for entry in zipped.infolist():
                if entry.is_dir():continue
                path=target/entry.filename
                assert path.resolve().is_relative_to(target.resolve());path.parent.mkdir(parents=True,exist_ok=True);path.write_bytes(zipped.read(entry))
    except Exception as error:print(name,str(error))
ndk=Path(r'C:\Users\Administrator\Documents\Codex\2026-12-13\new-chat-2\work\android\sdk\android-ndk-r26b')
toolchain=ndk/'toolchains/llvm/prebuilt/windows-x86_64'
compiler=toolchain/'bin/clang++.exe'
jobs={name:[third/name/(name+'.cpp')] for name in ['lpaq1','lpaq5','lpaq8','paq8f','paq8l','paq8o','paq8jd']}
zpaq=third/'zpaq715'
if (zpaq/'zpaq.cpp').is_file():jobs['zpaq']=[zpaq/'zpaq.cpp',zpaq/'libzpaq.cpp']
def compile(item):
    name,files=item;output=cache/('lib'+name+'runner.so')
    args=[str(compiler),'--target=aarch64-linux-android26','--sysroot='+str(toolchain/'sysroot'),'-O2','-std=c++11','-DNOASM','-DUNIX','-Dunix','-DNOJIT','-fPIE','-pie','-static-libstdc++','-pthread','-Wl,-z,max-page-size=16384','-Wl,-z,noexecstack','-o',str(output),*map(str,files)]
    result=subprocess.run(args,cwd=files[0].parent,capture_output=True,text=True,encoding='utf-8',errors='replace')
    (cache/(name+'.txt')).write_text(result.stdout+result.stderr,encoding='utf-8')
    if result.returncode==0:
        target=root/'project/libs/arm64-v8a'/output.name;target.write_bytes(output.read_bytes())
    return {'name':name,'passed':result.returncode==0,'error':result.stderr[-1200:] if result.returncode else '', 'bytes':output.stat().st_size if output.is_file() else 0}
with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
    results=list(pool.map(compile,jobs.items()))
(cache/'report.json').write_text(json.dumps(results,ensure_ascii=False,indent=2),encoding='utf-8')
for result in results:print(json.dumps(result,ensure_ascii=False))
