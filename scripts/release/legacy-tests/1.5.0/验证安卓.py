from pathlib import Path
import argparse,os,subprocess,sys
sys.stdout.reconfigure(encoding='utf-8')
source=Path(__file__).resolve().parent;workspace=source.parents[4]
parser=argparse.ArgumentParser();parser.add_argument('--build-dir',type=Path,required=True);args=parser.parse_args()
root=workspace/'缓存/验证/安卓1.5.0';root.mkdir(parents=True,exist_ok=True)
def java_tool(name):
    home = os.environ.get('JAVA_HOME')
    return str(Path(home) / 'bin' / name) if home else name
classpath=os.pathsep.join(map(str,[args.build_dir/'app.jar',*(source.parents[3] / 'android/android/project/libs').glob('*.jar')]))
classes=root/'classes';classes.mkdir(exist_ok=True)
subprocess.run([java_tool('javac.exe'),'-encoding','UTF-8','-cp',classpath,'-d',str(classes),str(source/'AndroidFeatures15.java')],check=True)
command=[java_tool('java.exe'),'-Dfile.encoding=UTF-8','-cp',str(classes)+os.pathsep+classpath,'AndroidFeatures15',str(root/'测试'),str(workspace/'缓存/验证/安卓1.4.0/主机组件/7z.exe')]
with (root/'功能日志.txt').open('w',encoding='utf-8') as output:result=subprocess.run(command,stdout=output,stderr=subprocess.STDOUT,timeout=900)
print((root/'功能日志.txt').read_text(encoding='utf-8'))
sys.exit(result.returncode)
