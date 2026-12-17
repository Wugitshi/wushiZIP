from pathlib import Path
import json, subprocess, sys, zipfile
sys.stdout.reconfigure(encoding='utf-8')
workspace=Path(__file__).resolve().parent.parent
root=workspace/'缓存/组件测试';root.mkdir(exist_ok=True)
(root/'payload.tar').write_bytes(b'test archive contents'*300)
tools=workspace/'PC/tools/peazip';jobs=[
('arc',[tools/'res/bin/arc/Arc.exe','a','-m3','-i0','result.arc','payload.tar']),
('pea',[tools/'pea.exe','PEA','result','0','PCOMPRESS2','SHA256','SHA256','SHA256','HIDDEN','FROMCL','payload.tar']),
('zpaq',[tools/'res/bin/zpaq/zpaq.exe','a','result.zpaq','payload.tar','-m1']),
('lpaq8',[tools/'res/bin/lpaq/lpaq8.exe','1','payload.tar','result.lpaq8']),
('bcm',[tools/'res/bin/quad/bcm.exe','payload.tar','result.bcm'])]
for name,args in jobs:
    try:
        result=subprocess.run(list(map(str,args)),cwd=root,capture_output=True,text=True,encoding='utf-8',errors='replace',timeout=30)
        (root/(name+'.txt')).write_text(result.stdout+result.stderr,encoding='utf-8')
        print(name,result.returncode,[(file.name,file.stat().st_size) for file in root.glob('result*')],result.stderr[-500:])
    except Exception as error:print(name,str(error))
with zipfile.ZipFile(workspace/'缓存/下载组件/upx-5.3.1-win64.zip') as archive:
    destination=tools/'res/bin/upx';destination.mkdir(exist_ok=True)
    for entry in archive.infolist():
        if entry.is_dir():continue
        relative=Path(*entry.filename.split('/')[1:]);target=destination/relative;assert target.resolve().is_relative_to(destination.resolve());target.parent.mkdir(parents=True,exist_ok=True);target.write_bytes(archive.read(entry))
