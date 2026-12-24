"""Build Android with an installed SDK and the original signing backup."""
from pathlib import Path
import argparse, json, os, shutil, subprocess, sys, tempfile, zipfile
import xml.etree.ElementTree as ET

root = Path(__file__).resolve().parent
sys.stdout.reconfigure(encoding='utf-8', errors='replace')
parser = argparse.ArgumentParser()
parser.add_argument('--sdk', default=os.environ.get('ANDROID_SDK_ROOT', str(root / 'sdk')))
parser.add_argument('--build-dir', type=Path)
options = parser.parse_args()
project = root / 'project'
sdk = Path(options.sdk).resolve()
tools = sdk / 'android-15'
if not (tools / 'aapt2.exe').is_file():
    tools = next((p for p in sorted((sdk / 'build-tools').glob('*'), reverse=True) if (p / 'aapt2.exe').is_file()), tools)
platform = sdk / 'android-35' / 'android.jar'
if not platform.is_file(): platform = sdk / 'platforms' / 'android-35' / 'android.jar'
java = Path(os.environ.get('JAVA_HOME', r'C:\Program Files\Java\jdk-25.0.2')) / 'bin'
manifest = ET.parse(project / 'AndroidManifest.xml').getroot()
version = manifest.attrib['{http://schemas.android.com/apk/res/android}versionName']
cache = root.parents[2] / '缓存' / '构建' / '安卓'
cache.mkdir(parents=True, exist_ok=True)
build = (options.build_dir or Path(tempfile.mkdtemp(prefix=version + '-', dir=cache))).resolve()
build.mkdir(parents=True, exist_ok=True)
staging = build / 'project'
shutil.copytree(project, staging)
project = staging
classes, generated, dex = (build / name for name in ('classes', 'generated', 'dex'))
for directory in (classes, generated, dex): directory.mkdir(exist_ok=False)
for path in (java / 'java.exe', tools / 'aapt2.exe', platform, root / 'deps' / 'ecj-3.38.0.jar', root / 'keys' / 'wushiZIP.p12', root / 'keys' / 'signing.json'):
    if not path.is_file(): raise FileNotFoundError('Required build input: ' + str(path))
env = os.environ.copy()
env.update(ANDROID_USER_HOME=str(cache / 'user'), GRADLE_USER_HOME=str(cache / 'gradle-user'), JAVA_HOME=str(java.parent))

def run(args):
    print('running', Path(str(args[0])).name, flush=True)
    result = subprocess.run([str(a) for a in args], cwd=build, env=env, capture_output=True, text=True, encoding='utf-8', errors='replace')
    if result.stdout: print(result.stdout[-4000:], flush=True)
    if result.stderr: print(result.stderr[-5000:], flush=True)
    if result.returncode: raise RuntimeError('Build command failed: ' + str(result.returncode))
    return result

assets = project / 'assets'
assets.mkdir(exist_ok=True)
(assets / 'help.txt').write_text('wushiZIP Android ' + version + '\n'
    '支持7-Zip ZS解压、MP4/MKV隐藏内容、Apate、Paranoia/SSE ENC、快速校验码和常用密码本。\n'
    '压缩/加密：7Z、ZIP/ZIPX、TAR、WIM、GZip、BZip2、XZ、Zstd、Brotli、LZ4、LZ5、Lizard、ENC、ZPAQ、LPAQ1/5/8、PAQ8F/L/O/JD。\n'
    '媒体格式分别选择 Steganographier MP4、MKV 附件、MP4 ZArchiver 和 Apate MP4。\n'
    '7Z 提供13种编码和6种加密；ZIP的8种编码均支持多语言密码，保留所选编码。\n'
    '支持压缩文件夹、数字分卷和单文件7Z的Windows自解压EXE；安卓不能运行EXE。\n'
    'ARC、PEA、BCM、UPX后端目前仅Windows提供；RAR/ISO/CAB等只读。\n'
    '密码本支持批量密码预检，多选、全选、显示所选密码与撤回。\n'
    '压缩页面可选ZIP密码编码、ZS编码名称、质量/字典范围与固实大小；支持拖入文件。\n'
    '分享菜单新增压缩/加密；可设置完整解压后的来源改名模板，默认关闭。\n'
    '压缩流先用 TAR 保存多个文件和目录；ZIP 支持可选多语言密码编码和 AES-256。\n'
    '自动解压内层失败会保留结果并提示部分完成；普通视频附件保留。\n'
    '统一密码、ENC独立密码和密码本编辑框均支持显示/隐藏，以及中文、日语等输入法。\n'
    '密码编码可自动尝试UTF-8、GBK、GB18030、Shift_JIS等；每条密码可指定编码。\n'
    '大型附加ZIP支持尾部附加数据；Store加密条目边解密边校验，显示处理进度。\n'
    '从文件管理器打开或分享至wushiZIP；分卷请同时选择全部卷。\n'
    '支持为单个文件设置归档与ENC密码，留空沿用全局和密码本，可选择成功后保存。\n'
    '压缩密码可选择成功后保存；密码本匹配分批预检并在完整校验后停止。\n'
    '可对已选文件一次计算CRC-32/64、MD5、SHA、SHA3、BLAKE2b和BLAKE3，不生成校验文件。\n'
    'ENC压缩可选10种算法和SSE v3/v4，解压支持v2/v3/v4。\n'
    '慎用：删除来源和清理中间压缩包默认关闭，仅完整成功时执行。\n'
    'ENC或外层解压还原出的分卷可与同时选择的后续分卷自动配对。\n'
    '解压全部成功后自动保存实际验证的非空密码，按密码文本去重。\n'
    '解压结果保存到已授权的来源目录或所选系统目录；无目录权限时先引导授权。\n'
    '完整解压并导出后从待处理列表移除任务，自动清理应用内副本；失败、取消、部分完成时保留任务。\n'
    '旧版或导出失败的应用内结果可从“查看结果”补导出；外部结果可直接查看和分享。\n'
    '源码、GPL及第三方许可随配套源码提供。\n', encoding='utf-8')
compiled = build / 'resources.zip'
run([tools / 'aapt2.exe', 'compile', '--dir', 'project/res', '-o', 'resources.zip'])
resources = build / 'resources.apk'
run([tools / 'aapt2.exe', 'link', '-o', 'resources.apk', '-I', platform, '--manifest', 'project/AndroidManifest.xml', '--java', 'generated', '-A', 'project/assets', '--auto-add-overlay', 'resources.zip'])
files = [p for p in (project / 'src').rglob('*.java') if p.name != 'EncAdapter.java'] + list(generated.rglob('*.java'))
jars = list((project / 'libs').glob('*.jar'))
classpath = os.pathsep.join(str(p.resolve()) for p in jars)
arguments = ['-source', '8', '-target', '8', '-encoding', 'UTF-8', '-bootclasspath', str(platform) + os.pathsep + str(tools / 'core-lambda-stubs.jar'), '-classpath', classpath, '-d', str(classes)] + [str(p.resolve()) for p in files]
argfile = build / 'javac.args'
argfile.write_text('\n'.join('"' + v.replace('\\', '\\\\').replace('"', '\\"') + '"' for v in arguments), encoding='utf-8')
run([java / 'java.exe', '-jar', root / 'deps' / 'ecj-3.38.0.jar', '-proc:none', '-warn:none', '@' + str(argfile)])
appjar = build / 'app.jar'
with zipfile.ZipFile(appjar, 'w', zipfile.ZIP_DEFLATED) as archive:
    for path in classes.rglob('*.class'): archive.write(path, path.relative_to(classes).as_posix())
run([java / 'java.exe', '-cp', tools / 'lib' / 'd8.jar', 'com.android.tools.r8.D8', '--min-api', '26', '--lib', platform, '--output', dex, appjar, *jars])
unsigned = build / 'unsigned.apk'
shutil.copy2(resources, unsigned)
with zipfile.ZipFile(unsigned, 'a', zipfile.ZIP_STORED) as archive:
    for path in dex.glob('*.dex'): archive.write(path, path.name)
    for path in (project / 'libs' / 'arm64-v8a').glob('*.so'): archive.write(path, 'lib/arm64-v8a/' + path.name)
aligned = build / 'aligned.apk'
run([tools / 'zipalign.exe', '-f', '-P', '16', '4', 'unsigned.apk', 'aligned.apk'])
key = json.loads((root / 'keys' / 'signing.json').read_text(encoding='utf-8-sig'))
env['WUSHIZIP_SIGNING_PASSWORD'] = key['password']
apk = build / ('wushiZIP-' + version + '-arm64.apk')
run([java / 'java.exe', '-jar', tools / 'lib' / 'apksigner.jar', 'sign', '--ks', root / 'keys' / 'wushiZIP.p12', '--ks-key-alias', key['alias'], '--ks-pass', 'env:WUSHIZIP_SIGNING_PASSWORD', '--key-pass', 'env:WUSHIZIP_SIGNING_PASSWORD', '--out', apk, aligned])
env.pop('WUSHIZIP_SIGNING_PASSWORD', None)
verification = run([java / 'java.exe', '-jar', tools / 'lib' / 'apksigner.jar', 'verify', '--verbose', '--print-certs', apk])
run([tools / 'zipalign.exe', '-c', '-P', '16', '4', apk.name])
badging = run([tools / 'aapt.exe', 'dump', 'badging', apk.name])
(build / 'verification.txt').write_text(verification.stdout, encoding='utf-8')
(build / 'badging.txt').write_text(badging.stdout, encoding='utf-8')
print('APK BUILT', apk, 'bytes', apk.stat().st_size, flush=True)
