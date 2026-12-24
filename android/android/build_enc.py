from pathlib import Path
import os,subprocess,zipfile,shutil
root=Path(__file__).resolve().parent
java=Path(os.environ.get('JAVA_HOME',r'C:\Program Files\Java\jdk-25.0.2'))/'bin'
out=root/'build'/'enc-classes';out.mkdir(parents=True,exist_ok=True)
args=root/'build'/'enc-sources.args'
files=list((root/'enc-src').rglob('*.java'))+[root/'EncAdapter.java']
args.write_text('\n'.join('"'+str(p.resolve()).replace('\\','\\\\')+'"' for p in files),encoding='utf-8')
p=subprocess.run([str(java/'javac.exe'),'--release','11','-encoding','UTF-8','-d',str(out),'@'+str(args)])
if p.returncode:raise SystemExit(p.returncode)
with zipfile.ZipFile(root/'enc-core.jar','w',zipfile.ZIP_DEFLATED) as z:
    for file in out.rglob('*.class'):z.write(file,file.relative_to(out).as_posix())
print('ENC core rebuilt')
