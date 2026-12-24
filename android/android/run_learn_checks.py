from pathlib import Path
import os,subprocess,zipfile,sys,json
root=Path(__file__).resolve().parent
env=os.environ.copy()
local_settings=root.parent/'android-learn-tests'/'fixture-settings.json'
if local_settings.exists():
    for name,value in json.loads(local_settings.read_text(encoding='utf-8')).items():env.setdefault(name,value)
sys.stdout.reconfigure(encoding='utf-8',errors='replace')
java=Path(os.environ.get('JAVA_HOME',r'C:\Program Files\Java\jdk-25.0.2'))/'bin'
out=root.parent/'android-learn-tests'/'classes';out.mkdir(parents=True,exist_ok=True)
sdk=root/'sdk'/'android-35'/'android.jar';stubs=root/'sdk'/'android-15'/'core-lambda-stubs.jar'
libs=[p.resolve() for p in (root/'project'/'libs').glob('*.jar')]
cp=os.pathsep.join(map(str,libs))
files=[p for p in (root/'project'/'src'/'com'/'wushizip'/'core').glob('*.java') if p.name!='EncAdapter.java']+[root/'project'/'src'/'com'/'wushizip'/'android'/'PasswordStore.java',root/'LearnChecks.java']
args=out.parent/'learn.args';command=['-source','8','-target','8','-encoding','UTF-8','-bootclasspath',str(sdk.resolve())+os.pathsep+str(stubs.resolve()),'-classpath',cp,'-d',str(out.resolve())]+[str(p.resolve()) for p in files]
args.write_text('\n'.join('"'+v.replace('\\','\\\\')+'"' for v in command),encoding='utf-8')
p=subprocess.run([str(java/'java.exe'),'-jar',str(root/'deps'/'ecj-3.38.0.jar'),'-proc:none','-warn:none','@'+str(args)],capture_output=True,text=True,encoding='utf-8',errors='replace')
if p.returncode:print(p.stdout,p.stderr);sys.exit(p.returncode)
jar=out.parent/'learn-tests.jar'
with zipfile.ZipFile(jar,'w',zipfile.ZIP_DEFLATED) as z:
    for file in out.rglob('*.class'):z.write(file,file.relative_to(out).as_posix())
p=subprocess.run([str(java/'java.exe'),'-Xmx1g','-Dfile.encoding=UTF-8','-cp',str(jar.resolve())+os.pathsep+cp+os.pathsep+str(sdk.resolve()),'LearnChecks'],env=env,capture_output=True,text=True,encoding='utf-8',errors='replace',timeout=180)
(out.parent/'results.txt').write_text(p.stdout+'\n'+p.stderr,encoding='utf-8');print(p.stdout,p.stderr)
checks=[{'name':line[:-5],'passed':True} for line in p.stdout.splitlines() if line.endswith(' PASS')]
(out.parent/'results.json').write_text(json.dumps({'passed':len(checks),'total':14,'allPassed':p.returncode==0 and len(checks)==14,'tests':checks,'实机验证':False},ensure_ascii=False,indent=2),encoding='utf-8')
sys.exit(p.returncode)
