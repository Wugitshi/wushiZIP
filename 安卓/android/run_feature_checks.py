"""Compile and run isolated Android 1.6 core checks with the installed SDK."""
from pathlib import Path
import argparse,json,os,subprocess,sys,time,uuid

root=Path(__file__).resolve().parent
workspace=root.parents[2]
parser=argparse.ArgumentParser()
parser.add_argument('--sdk',type=Path,required=True)
parser.add_argument('--tool',type=Path,default=workspace/'PC/tools/7zip/7z.exe')
parser.add_argument('--output',type=Path,default=workspace/'缓存/验证/安卓1.6.0')
options=parser.parse_args()
out=options.output.resolve();out.mkdir(parents=True,exist_ok=True)
classes=out/'classes';classes.mkdir(exist_ok=True)
java=Path(os.environ.get('JAVA_HOME',r'C:/Program Files/Java/jdk-25.0.2'))/'bin/java.exe'
sdk=options.sdk.resolve()
libs=[p.resolve() for p in (root/'project/libs').glob('*.jar')]
cp=os.pathsep.join(map(str,libs))
files=[p for p in (root/'project/src').rglob('*.java') if p.name!='EncAdapter.java']+[root/'FeatureChecks.java']
arguments=['-source','8','-target','8','-encoding','UTF-8','-bootclasspath',str(sdk/'android-35/android.jar')+os.pathsep+str(sdk/'android-15/core-lambda-stubs.jar'),'-classpath',cp,'-d',str(classes)]+list(map(str,files))
args=out/'feature.args';args.write_text('\n'.join('"'+v.replace('\\','\\\\').replace('"','\\"')+'"' for v in arguments),encoding='utf-8')
sys.stdout.reconfigure(encoding='utf-8',errors='replace')
compile=subprocess.run([str(java),'-jar',str(root/'deps/ecj-3.38.0.jar'),'-proc:none','-warn:none','@'+str(args)],capture_output=True,text=True,encoding='utf-8',errors='replace')
(out/'compile.txt').write_text(compile.stdout+'\n'+compile.stderr,encoding='utf-8')
if compile.returncode:print(compile.stdout,compile.stderr);sys.exit(compile.returncode)
testroot=out/('测试-'+uuid.uuid4().hex)
classpath=str(classes)+os.pathsep+cp+os.pathsep+str(sdk/'android-35/android.jar')
start=time.monotonic()
result=subprocess.run([str(java),'-Xmx1g','-Dfile.encoding=UTF-8','-cp',classpath,'com.wushizip.core.FeatureChecks',str(testroot),str(options.tool.resolve())],capture_output=True,text=True,encoding='utf-8',errors='replace',timeout=300)
(out/'功能回归.txt').write_text(result.stdout+'\n'+result.stderr,encoding='utf-8')
checks=[{'name':line[5:],'passed':True} for line in result.stdout.splitlines() if line.startswith('PASS ')]
report={'passed':len(checks),'total':29,'allPassed':result.returncode==0 and len(checks)==29,'elapsedSeconds':round(time.monotonic()-start,3),'tests':checks,'realDeviceValidated':False,'testOutput':str(testroot)}
(out/'功能回归.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
print(result.stdout,result.stderr)
sys.exit(result.returncode)
