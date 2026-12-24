"""Validate only Android result delivery and queue behavior; no password search tests."""
from pathlib import Path
import argparse, json, os, subprocess, uuid

parser=argparse.ArgumentParser()
parser.add_argument('--build-dir',type=Path,required=True)
args=parser.parse_args()
source=Path(__file__).resolve().parent
workspace=source.parents[2]
output=workspace/'缓存/验证'/('安卓输出验证-'+uuid.uuid4().hex)
classes=output/'classes'
classes.mkdir(parents=True)
java=Path(os.environ.get('JAVA_HOME',r'C:\Program Files\Java\jdk-25.0.2'))/'bin'
classpath=os.pathsep.join(map(str,[args.build_dir.resolve()/'app.jar',*(source.parents[1] / 'android/android/project/libs').glob('*.jar')]))

def run(arguments):
    result=subprocess.run(list(map(str,arguments)),capture_output=True,text=True,encoding='utf-8',errors='replace')
    with (output/'log.txt').open('a',encoding='utf-8') as log:log.write(result.stdout+result.stderr)
    if result.returncode:raise RuntimeError('Result output validation failed; see '+str(output/'log.txt'))
    print(result.stdout.strip(),flush=True)

run([java/'javac.exe','-encoding','UTF-8','-cp',classpath,'-d',classes,source/'ResultDeliveryChecks.java',source/'AndroidOutputIntegration.java'])
runtime=str(classes)+os.pathsep+classpath
run([java/'java.exe','-Dfile.encoding=UTF-8','-cp',runtime,'ResultDeliveryChecks',output/'transaction'])
run([java/'java.exe','-Dfile.encoding=UTF-8','-cp',runtime,'AndroidOutputIntegration',output/'integration',workspace/'PC/tools/7zip/7z.exe'])
reports=[json.loads((output/path).read_text(encoding='utf-8')) for path in ['transaction/result-delivery.json','integration/integration.json']]
report={'passed':sum(item['passed'] for item in reports),'total':sum(item['total'] for item in reports),'reports':reports,'AndroidDeviceTested':False,'BuildDirectory':str(args.build_dir.resolve())}
(output/'结果输出回归.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
print('REPORT',output/'结果输出回归.json')
