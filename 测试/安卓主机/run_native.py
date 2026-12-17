from pathlib import Path
import os, subprocess, sys
root=Path(__file__).resolve().parent
workspace=root.parents[1]
original=Path(r'C:\Users\Administrator\Documents\Codex\2026-12-13\new-chat-2\work')
source=(original/'android/CoreChecks.java').read_text(encoding='utf-8')
source=source.replace('new File("work/app/assets/tools/7zip/7z.exe")','new File("'+(workspace/'tools/7zip/7z.exe').as_posix()+'")')
source=source.replace('new File("work/android-core-tests")','new File("'+(root/'native-output').as_posix()+'")')
source=source.replace('"work/','"'+original.as_posix()+'/')
file=root/'CoreChecks.java';file.write_text(source,encoding='utf-8')
java=Path(r'C:\Program Files\Java\jdk-25.0.2\bin')
classpath=os.pathsep.join(map(str,[workspace/'android-release-1.2.4/app.jar',*(workspace/'安卓/源码/android/project/libs').glob('*.jar')]))
subprocess.run([str(java/'javac.exe'),'-encoding','UTF-8','-cp',classpath,'-d',str(root/'classes'),str(file)],check=True)
result=subprocess.run([str(java/'java.exe'),'-Dfile.encoding=UTF-8','-cp',str(root/'classes')+os.pathsep+classpath,'CoreChecks'],capture_output=True,text=True,encoding='utf-8',errors='replace')
(root/'native-core-checks.txt').write_text(result.stdout+result.stderr,encoding='utf-8')
sys.stdout.reconfigure(encoding='utf-8');print(result.stdout,result.stderr);sys.exit(result.returncode)
