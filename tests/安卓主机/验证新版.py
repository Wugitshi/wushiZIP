from pathlib import Path
import argparse, json, os, shutil, subprocess, sys
sys.stdout.reconfigure(encoding='utf-8')
source=Path(__file__).resolve().parent
workspace=source.parents[2]
parser=argparse.ArgumentParser();parser.add_argument('--build-dir',type=Path,required=True);args=parser.parse_args()
root=workspace/'缓存/验证/安卓1.4.0';root.mkdir(parents=True,exist_ok=True)
tools=root/'主机组件';tools.mkdir(exist_ok=True)
pc=workspace/'PC/tools'
for name in ['7z.exe','7z.dll']:shutil.copy2(pc/'7zip'/name,tools/name)
for name in ['zpaq','lpaq1','lpaq5','lpaq8','paq8f','paq8l','paq8o','paq8jd']:
    directory='zpaq' if name=='zpaq' else 'lpaq' if name.startswith('lpaq') else 'paq'
    shutil.copy2(pc/'peazip/res/bin'/directory/(name+'.exe'),tools/('lib'+name+'runner.so'))
java=Path(r'C:\Program Files\Java\jdk-25.0.2\bin')
classpath=os.pathsep.join(map(str,[args.build_dir/'app.jar',*(source.parents[1] / 'android/android/project/libs').glob('*.jar')]))
classes=root/'classes';classes.mkdir(exist_ok=True)
subprocess.run([str(java/'javac.exe'),'-encoding','UTF-8','-cp',classpath,'-d',str(classes),str(source/'AndroidExpansion.java')],check=True)
command=[str(java/'java.exe'),'-Dfile.encoding=UTF-8','-cp',str(classes)+os.pathsep+classpath,'AndroidExpansion',str(root/'测试'),str(tools/'7z.exe'),str(pc/'media/cover.mp4'),str(pc/'media/cover.mkv'),str(pc/'7zip/7z.sfx')]
with (root/'扩展日志.txt').open('w',encoding='utf-8') as output:
    result=subprocess.run(command,stdout=output,stderr=subprocess.STDOUT,timeout=900)
print((root/'扩展日志.txt').read_text(encoding='utf-8'))
sys.exit(result.returncode)
