"""Validate and deliver 1.6.0 locally, preserving user data and signing identity."""
from pathlib import Path
import argparse, hashlib, io, json, shutil, zipfile
from PIL import Image

source = Path(__file__).resolve().parents[2]
workspace = source.parent
version = '1.6.0'
parser = argparse.ArgumentParser()
parser.add_argument('--build-dir', type=Path, required=True)
parser.add_argument('--pc-build-dir', type=Path, required=True)
args = parser.parse_args()
build, pcbuild = args.build_dir.resolve(), args.pc_build_dir.resolve()
assert build.is_relative_to(workspace) and pcbuild.is_relative_to(workspace)
apk, exe = build / f'wushiZIP-{version}-arm64.apk', pcbuild / 'wushiZIP.exe'
assert apk.is_file() and exe.is_file()
certificate = '5d41cac1543a56526fbd69168e39c63501511323602736b895a02ec48d4214ad'
verification = (build / 'verification.txt').read_text(encoding='utf-8')
assert certificate in verification
assert all(f'Verified using v{i} scheme' in verification for i in [2, 3])
assert 'Verified using v2 scheme (APK Signature Scheme v2): true' in verification
assert 'Verified using v3 scheme (APK Signature Scheme v3): true' in verification
assert "versionCode='160' versionName='1.6.0'" in (build / 'badging.txt').read_text(encoding='utf-8')

def digest(file):
    with file.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()

def load_report(relative):
    report = json.loads((workspace / relative).read_text(encoding='utf-8-sig'))
    assert report['total'] > 0 and report['passed'] == report['total'], relative
    return {'通过': report['passed'], '总数': report['total'], '报告': relative}

report_paths = [
    '缓存/验证/1.6.0/密码性能/回归报告.json',
    '缓存/验证/1.6.0/PC回归/回归测试报告.json',
    '缓存/验证/1.6.0/UI/results.json',
    '缓存/验证/1.6.0/扩展回归.json',
    '缓存/验证/安卓1.6.0/功能回归.json',
    '缓存/验证/1.6.0/发布验收.json',
]
reports = {path: load_report(path) for path in report_paths}
acceptance = json.loads((workspace / '缓存/验证/1.6.0/发布验收.json').read_text(encoding='utf-8-sig'))
assert acceptance.get('artifacts') == {'EXE': digest(exe), 'APK': digest(apk)}, '成品已变化：请对指定EXE和APK重新运行发布验收'
with zipfile.ZipFile(apk) as archive:
    for file in (source / 'android/android/project/libs/arm64-v8a').glob('*.so'):
        assert archive.read('lib/arm64-v8a/' + file.name) == file.read_bytes()
    for density in ['mdpi', 'hdpi', 'xhdpi', 'xxhdpi', 'xxxhdpi']:
        actual = Image.open(io.BytesIO(archive.read(f'res/mipmap-{density}-v4/ic_launcher.png'))).convert('RGBA')
        expected = Image.open(source / f'android/android/project/res/mipmap-{density}/ic_launcher.png').convert('RGBA')
        assert actual.size == expected.size and actual.tobytes() == expected.tobytes()

data = workspace / 'PC/data'
def data_hashes():
    return {str(p.relative_to(data)): digest(p) for p in data.rglob('*') if p.is_file()} if data.is_dir() else {}
original_data = data_hashes()

def backup(file, category):
    assert file.resolve().is_relative_to(workspace)
    if not file.is_file(): return
    folder = workspace / '缓存/旧版本' / category
    folder.mkdir(parents=True, exist_ok=True)
    target = folder / (file.stem + '-' + digest(file)[:12] + file.suffix)
    if target.exists() and digest(target) == digest(file): return
    shutil.copy2(file, target)

active = workspace / 'PC/wushiZIP.exe'
if active.exists() and digest(active) != digest(exe): backup(active, 'PC')
shutil.copy2(exe, active)
for old in (workspace / '安卓').glob('wushiZIP-*.apk'):
    if old.name != apk.name:
        backup(old, '安卓')
        old.unlink()
    elif digest(old) != digest(apk):
        backup(old, '安卓')
shutil.copy2(apk, workspace / '安卓' / apk.name)

updates = '''wushiZIP 1.6.0 · 2026-12-15
1. Windows按钮增加悬停及按下动画，Android使用触摸反馈。
2. 修正密码圆点的绘制、裁剪和滚动位置，保留真实输入框及中文/日语输入法支持。
3. “压缩 / 加密”页面密码输入框下可勾选“压缩成功后将此密码保存到密码本”，默认关闭。只在压缩完整成功后保存非空密码，重复密码自动跳过。
4. 主界面“使用密码本自动尝试”默认开启。ZIP密码本按小批次预检；通过校验并成功解压后立即停止，不再等待整个密码本。密码字节去重，校验头碰撞仍须通过完整解密校验。正确密码靠后时仍须继续尝试；7Z/ENC高成本派生仍受格式限制。
5. 任务列表选中一个或多个文件，点击“单独密码”（或右键菜单）设置统一密码与ENC密码。留空使用全局及密码本；“完整成功后允许将这些密码保存到密码本”默认勾选，可自行关闭。
6. 主界面“完整成功后删除原文件（慎用）”默认关闭，仅完整成功后尝试删除实际使用的原文件/分卷。取消、失败、内层部分完成时不执行。
7. 主界面“只保留最终文件”默认关闭；完整展开后删除输出中的中间归档，保留最终内容。出现未展开的内层时保留中间文件。仅提取普通字体、字幕等附件的MKV保留视频原件。
8. 压缩页面选择7Z并设置密码后，可勾选“加密文件头”（默认勾选），整体保护文件名及头部元数据。现有后端没有“独立加密hash值”的功能，因此此部分仍有后端能力限制。
9. 在“压缩 / 加密”页面切换格式与编码，会隐藏不适用的压缩级别、密码、加密算法、分卷、质量、预处理、线程、字典、封面、密码编码、固实大小等设置。文件拖入列表固定为160逻辑像素，切换格式不再扩大；选项区域随窗口剩余高度滚动。
10. 移除单独的“加密文件夹”入口；普通压缩仍可添加目录。
11. “压缩 / 加密”页面底部增加进度条，显示真实的文件准备字节进度及后端阶段进度；不报告百分比的后端显示处理中。
12. 将分卷一起添加或拖入解压任务即可自动配对，无需额外开关。ENC解开得到payload.zip.001后，可匹配原始payload.zip.002，或预解密本批显式添加的payload.zip.002.enc等连续后续卷。后续ENC可使用其单独密码，添加顺序不影响首卷优先；数字卷号支持3位及以上。要求保持同名分卷关系；任意改名或其他封装组合不保证配对。原始卷与ENC卷同号冲突会停止，坏卷、缺卷和取消时保留原件，未实际使用的999等分卷不删除。

删除原文件会直接删除，慎用。分卷有歧义、缺失或无法完全展开时，先保留原件再处理。
自动改名仍默认关闭，默认模板{}（），保留扩展名。与删除原文件同时开启时，删除优先。
Windows已完成主机及成品回归；Android完成编译、签名和主机核心验证，未连接手机进行实机测试。
原PC密码本保持不变；APK沿用原证书；Windows与Android沿用用户提供的图标。
'''
formats = (workspace / 'PC/格式支持1.5.0.txt').read_text(encoding='utf-8').replace('wushiZIP 1.5.0', 'wushiZIP 1.6.0')
formats = '\n'.join(line for line in formats.splitlines() if '“加密文件夹”' not in line) + '\n'
formats += '\n1.6：7Z加密文件头整体保护文件名、目录及头部元数据，无独立hash加密开关；压缩设置按实际能力显示。\n'
guide = '''wushiZIP 1.6.0 使用说明
Windows10/11 64位。保留PC目录中的tools、licenses及data。
添加/拖入文件后点击一键解压；选中任务点击“单独密码”可覆盖该文件的统一或ENC密码，留空使用全局设置及密码本。
分卷请同时加入任务；ENC解开的首卷可匹配原始后续卷，或本批显式加入的同名连续后续ENC卷，如payload.zip.001.enc和payload.zip.002.enc。可为每卷单独设置密码，添加顺序不限；请保留卷号与同名关系，同号冲突会停止配对，缺卷不跳过。
密码可显示/隐藏，支持中文、日语输入法；管理密码本支持多选、全选、显示所选与撤回。
删除原文件、只保留最终结果和自动改名默认关闭。完整成功才执行，内层失败会保留原件及中间压缩包。
压缩/加密页面添加文件或目录，选择格式与编码；支持的选项自动显示。可选择成功后保存压缩密码。
四种媒体模式独立选择：Steganographier MP4、MKV附件、MP4 ZArchiver、Apate MP4。
已有输出不覆盖；取消会清理本次未完成输出。

命令行示例：
wushiZIP.exe --compress "文件夹" --output "输出.7z" --format 7z --method ZSTD --codec-level 22
wushiZIP.exe --compress "文件夹" --output "输出.zip" --format zip --password-stdin --save-password
wushiZIP.exe --extract "首卷.enc" --companion "payload.zip.002" --enc-password-stdin --final-files-only
--delete-original：完整成功后删除实际使用的来源（慎用）；命令行默认保留原件。
--final-files-only：只保留最后展开的结果；--companion可重复指定配对分卷。
--password-encoding选择ZIP密码字节编码；--solid固实大小；--volume-size分卷；--sfx创建Windows自解压。
--rename-after及--rename-template "{}（）【】"设置成功后的改名；（）中的密码会写入文件名。
--data-dir可使用独立配置目录；--report报告不记录密码。密码请从标准输入传递。
右键菜单原路径不变；移动软件后重新运行安装右键菜单.cmd。
'''
android = '''wushiZIP Android 1.6.0
Android8.0/API26以上、ARM64；原签名可覆盖升级。
添加文件/文件夹，或从系统文件管理器分享。任务可设置单独统一密码与ENC密码，空值回退到全局/密码本。
同批同名分卷可自动配对；后续卷如payload.zip.002.enc可使用各自单独密码预解密匹配。须保留同名卷号关系并连续加入，不保证任意改名或其他封装组合。
可选只保留最终结果及完整成功后删除原件（慎用），默认关闭。系统来源删除需要写权限，失败保留并提示。
结果保留在应用内，可查看、分享或导出到所选系统目录。
未连接手机实机验证，输入法、KeyStore、SAF授权与不同系统文件管理器需实机确认。
''' + updates + '\n' + formats
source_readme = '''wushiZIP 1.6.0 源代码
PC/：WPF与Windows核心。android/android/project/：Android界面及Java核心。icons/：用户提供原图。
third-party/、android/android/native/和enc-src/：随附后端对应源码与许可。
解压源码ZIP后，将顶层wushiZIP-源代码目录命名为“源代码”，与成品PC目录并列；构建脚本依赖此布局，缓存写入上级“缓存”目录。
Windows：.NET9 SDK、JDK；运行python scripts/build/windows.py，构建输出放到上级缓存目录。
完整功能与回归依赖配套PC/tools后端及媒体样例；请保留发布包中的PC目录。SharpCompress通过NuGet还原，离线需另备NuGet缓存。
Android：运行android/android/build_android.py --sdk "SDK目录" --build-dir "新的空目录"，需要API35/build-tools35.0.1/JDK。
源码包含Android JAR依赖、ARM64后端、原生后端源码、测试及Directory.Build.props；Android SDK/NDK和.NET SDK需自行安装。部分原生重建脚本的NDK路径需按本机位置调整。
修改后端时使用对应build_native.py/build_extra_native.py。沿用原签名需单独配置keys；源码ZIP不包含签名材料或密码本。
python scripts/release/发布1.6.0.py --build-dir "安卓构建目录" --pc-build-dir "PC发布目录"会校验新回归、证书、图标及用户数据并本地交付。
tests/ 含PC、Java主机、UI及密码性能验证；结果位于上级缓存/验证/1.6.0及安卓1.6.0。
Android尚未手机实机验证。独立hash加密、BALZ/QUAD后端未提供；RAR/ISO/CAB等保持只读。
'''
for relative, content in [('PC/更新说明1.6.0.txt', updates), ('PC/格式支持1.6.0.txt', formats),
                          ('PC/使用说明.txt', guide), ('安卓/安卓使用说明.txt', android),
                          ('源代码/PC/README-源码.txt', source_readme),
                          ('源代码/android/README.txt', android + '\n' + source_readme)]:
    target = source / Path(relative).relative_to("源代码") if Path(relative).parts[0] == "源代码" else workspace / relative
    target.write_text(content, encoding='utf-8')
shutil.copy2(build / 'project/assets/help.txt', source / 'android/android/project/assets/help.txt')
assert data_hashes() == original_data

def allowed(relative):
    if relative.parts[0] == 'artifacts':
        return False
    return not (relative.parts[:3] == ('android', 'android', 'keys') or relative.name in {'安卓签名备份.zip', 'signing.json'}
        or relative.suffix.lower() in {'.p12', '.pfx', '.jks', '.keystore', '.pyc', '.o', '.obj', '.class', '.apk'}
        or (relative.suffix.lower() == '.zip' and relative.parts[0] != 'third-party')
        or any(p in {'__pycache__', '.git', '.nuget', 'bin', 'obj', '_o', '_android_arm64'} for p in relative.parts))
archive_dir = source / 'artifacts/releases'
archive_dir.mkdir(parents=True, exist_ok=True)
archive = archive_dir / f'wushiZIP-{version}-源代码.zip'
with zipfile.ZipFile(archive, 'w', zipfile.ZIP_DEFLATED, compresslevel=6) as zipped:
    for file in source.rglob('*'):
        relative = file.relative_to(source)
        if file.is_file() and allowed(relative): zipped.write(file, 'wushiZIP-源代码/' + relative.as_posix())
with zipfile.ZipFile(archive) as zipped:
    assert zipped.testzip() is None
    assert not any('/keys/' in name or name.endswith(('.p12', '.keystore', '/signing.json')) or '安卓签名备份.zip' in name for name in zipped.namelist())
    # Preserve build configuration, test sources/dependencies and bundled third-party sources.
    required = [file for file in source.rglob('*') if file.is_file() and file.relative_to(source).parts[0] != 'artifacts' and
                (file.suffix.lower() in {'.cs', '.csproj', '.props', '.targets', '.py', '.ps1', '.java', '.c', '.cpp', '.h', '.jar', '.so'}
                 or (file.suffix.lower() == '.zip' and file.relative_to(source).parts[0] == 'third-party'))
                and not any(part in {'bin', 'obj', '.git', '.nuget', '__pycache__', '_o', '_android_arm64'} for part in file.relative_to(source).parts)]
    names = set(zipped.namelist())
    assert all('wushiZIP-源代码/' + file.relative_to(source).as_posix() in names for file in required), '源码包遗漏构建或测试依赖'

def checksum(folder, files):
    (folder / 'SHA256SUMS.txt').write_text('\n'.join(digest(f) + '  ' + f.relative_to(folder).as_posix() for f in sorted(files)) + '\n', encoding='utf-8')
records = {'版本': version, '日期': '2026-12-15', '验证': reports, '证书SHA256': certificate,
           'Android实机验证': False, '用户数据保持一致': data_hashes() == original_data,
           'EXE': str(active), 'APK': str(workspace / '安卓' / apk.name), '源码': str(archive),
           '文件SHA256': {str(file.relative_to(workspace)): digest(file) for file in [active, workspace / '安卓' / apk.name, archive]},
           '限制': ['无独立hash加密', 'BALZ/QUAD缺后端', 'Android未实机测试']}
(workspace / '缓存/验证/发布1.6.0报告.json').write_text(json.dumps(records, ensure_ascii=False, indent=2), encoding='utf-8')
(workspace / '安卓/安卓验证报告.json').write_text(json.dumps(records, ensure_ascii=False, indent=2), encoding='utf-8')
(workspace / 'README.txt').write_text('wushiZIP 1.6.0\nPC/wushiZIP.exe：最新Windows程序。\n安卓/wushiZIP-1.6.0-arm64.apk：最新Android安装包。\n源代码/：源码、图标、测试、第三方源码及源码ZIP。\n缓存/：构建、验证、下载及旧版本。\n详见PC/更新说明1.6.0.txt；Android未手机实机验证。\n', encoding='utf-8')
# Write final reports and guides before checksums so the delivered lists are current.
checksum(workspace / 'PC', (p for p in (workspace / 'PC').rglob('*') if p.is_file() and p.name != 'SHA256SUMS.txt' and 'data' not in p.relative_to(workspace / 'PC').parts))
checksum(workspace / '安卓', (p for p in (workspace / '安卓').iterdir() if p.is_file() and p.name != 'SHA256SUMS.txt'))
checksum(workspace, [active, workspace / 'PC/SHA256SUMS.txt', workspace / '安卓' / apk.name, workspace / '安卓/SHA256SUMS.txt', archive])
print('Packaged', version, 'EXE', active.stat().st_size, 'APK', apk.stat().st_size, 'source', archive.stat().st_size)
