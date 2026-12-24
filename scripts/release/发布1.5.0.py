"""Validate, install and package wushiZIP 1.5.0 in the requested local layout."""
from pathlib import Path
import argparse, hashlib, io, json, shutil, zipfile
from PIL import Image

source=Path(__file__).resolve().parents[2];workspace=source.parent;version='1.5.0'
parser=argparse.ArgumentParser();parser.add_argument('--build-dir',type=Path,required=True);parser.add_argument('--pc-build-dir',type=Path,required=True);args=parser.parse_args()
build=args.build_dir.resolve();pcbuild=args.pc_build_dir.resolve()
assert build.is_relative_to(workspace) and pcbuild.is_relative_to(workspace)
apk=build/('wushiZIP-'+version+'-arm64.apk');exe=pcbuild/'wushiZIP.exe';assert apk.is_file() and exe.is_file()
verification=(build/'verification.txt').read_text(encoding='utf-8');certificate='5d41cac1543a56526fbd69168e39c63501511323602736b895a02ec48d4214ad'
assert 'Verified using v2 scheme (APK Signature Scheme v2): true' in verification and 'Verified using v3 scheme (APK Signature Scheme v3): true' in verification and certificate in verification
assert "versionCode='150' versionName='1.5.0'" in (build/'badging.txt').read_text(encoding='utf-8')
reports={}
for name,relative in {'Windows新增功能': '缓存/验证/1.5.0/功能回归.json', 'Windows旧功能': '缓存/验证/回归测试报告.json', 'Windows兼容修复': '缓存/验证/1.5.0/兼容回归报告.json', '安卓新增主机功能': '缓存/验证/安卓1.5.0/测试/功能回归.json', '安卓旧功能主机': '缓存/验证/安卓1.5.0/兼容/扩展回归.json', '发布组件': '缓存/验证/1.5.0/组件验证.json', '正式EXE验收': '缓存/验证/1.5.0/成品验收.json', '安卓问题回归': '缓存/验证/安卓1.5.0/问题回归.json'}.items():
    report=json.loads((workspace/relative).read_text(encoding='utf-8-sig'));assert report['passed']==report['total'] and report['total']>0,(name,report['passed'],report['total'])
    reports[name]={'通过':report['passed'],'总数':report['total'],'报告':relative}
with zipfile.ZipFile(apk) as archive:
    for file in (source/'android/android/project/libs/arm64-v8a').glob('*.so'):assert archive.read('lib/arm64-v8a/'+file.name)==file.read_bytes()
    for density in ['mdpi','hdpi','xhdpi','xxhdpi','xxxhdpi']:
        actual=Image.open(io.BytesIO(archive.read('res/mipmap-'+density+'-v4/ic_launcher.png'))).convert('RGBA')
        expected=Image.open(source/('android/android/project/res/mipmap-'+density+'/ic_launcher.png')).convert('RGBA')
        assert actual.size==expected.size and actual.tobytes()==expected.tobytes()
def digest(file):
    with file.open('rb') as stream:return hashlib.file_digest(stream,'sha256').hexdigest()
data=workspace/'PC/data'
def data_hashes():return {str(p.relative_to(data)):digest(p) for p in data.rglob('*') if p.is_file()} if data.is_dir() else {}
original_data=data_hashes()
def backup(file,category):
    assert file.resolve().is_relative_to(workspace)
    if not file.is_file():return
    folder=workspace/'缓存/旧版本'/category;folder.mkdir(parents=True,exist_ok=True);target=folder/file.name
    if target.exists():target=folder/(file.stem+'-'+digest(file)[:12]+file.suffix)
    if target.exists() and digest(target)==digest(file):return
    shutil.move(str(file),str(target))
active=workspace/'PC/wushiZIP.exe'
if active.exists() and digest(active)!=digest(exe):
    folder=workspace/'缓存/旧版本/PC';folder.mkdir(parents=True,exist_ok=True);previous=folder/('wushiZIP-before-1.5.0-'+digest(active)[:12]+'.exe')
    if not previous.exists():shutil.copy2(active,previous)
shutil.copy2(exe,active)
for old in (workspace/'安卓').glob('wushiZIP-*.apk'):
    if old.name!=apk.name:backup(old,'安卓')
shutil.copy2(apk,workspace/'安卓'/apk.name)
for old in (workspace/'PC').glob('更新说明*.txt'):
    if '1.5.0' not in old.name:backup(old,'说明')

updates='''wushiZIP 1.5.0 · 2026-12-16
1. 大密码本加速：ZIP加密头只读一次，密码/编码字节去重，批量预检后再正式解压；本轮成功密码优先复用。7Z/RAR和可用独立后端采用有界并行。PEA提供现代加密密码校验，避免错误密码进入图形提示。特殊高成本密码派生仍受格式本身限制。
2. 压缩页面可选ZIP及媒体ZIP密码编码，不添加BOM，不能表示的字符会明确报错。7Z、ENC等格式遵循固定密码规则。
3. Windows文件、文件夹右键新增“wushiZIP 压缩 / 加密”。安卓分享菜单增加同名入口。
4. 编码质量和字典MiB显示当前算法范围，并在压缩前校验。字典0表示默认，过大值不会静默截断。
5. 加入ZS显示名称：LZMA2, Fast [std]、标准编码，以及四种Lizard模式；映射到实际原生编码和质量区间。
6. 固实大小提供Auto、固实、非固实、16M–64G和5%–100%等，可自定义；百分比按输入文件总大小计算。
7. 压缩页面支持拖入文件及文件夹，并保留多选移除。
8. 修复主页面选中文件按Delete不能移除的问题；只移除任务列表，不删除原文件。
9. 完整解压后可按模板更改原压缩包名称，默认关闭，默认模板{}（）。{}原名，（）/()成功密码，【】完成时间；也支持{name}、{password}、{time}、{duration}。保留原扩展名、同组分卷与同名文件，失败或部分完成不改名。分卷改名失败会回滚。
10. 密码本增加Ctrl/Shift多选、全选、显示/隐藏所选密码、批量删除和撤回。Windows撤回后点击保存生效，关闭重开仍可恢复上次保存前的密码本；Android管理窗口删除/撤回自动保存。大密码本自动限制撤回缓存，最多64步。

修复子进程无换行输出/交互密码提示的等待，并确保结束后终止本任务的子进程，避免锁住临时目录。
原有GitHub #1–#6、30种PC/26种Android创建格式、自解压、分卷、独立媒体格式及多语言密码保留。
安卓尚未进行手机实机验证；SAF来源改名需要系统授予写权限，不支持改名的来源会保留原名并提示。
BALZ/QUAD当前仍缺少后端；RAR/ISO/CAB等仍仅支持解压。签名与提供的图标保持一致，原PC密码本不覆盖。
'''
formats='''wushiZIP 1.5.0 格式支持
两端可创建（26种）：7Z、ZIP、ZIPX、TAR、WIM、GZip/TAR.GZ、BZip2/TAR.BZ2、XZ/TAR.XZ、
Zstandard/TAR.ZST、Brotli/TAR.BR、LZ4/TAR.LZ4、LZ5/TAR.LZ5、Lizard/TAR.LIZ、ENC、
Steganographier MP4、Steganographier MKV附件、MP4 ZArchiver、Apate MP4、
ZPAQ、LPAQ1、LPAQ5、LPAQ8、PAQ8F、PAQ8L、PAQ8O、PAQ8JD。
Windows另可创建ARC、PEA、BCM、UPX（合计30种）。
流压缩和老压缩器先打包TAR，保留多文件、文件夹、中文文件名与空目录。
QUAD/BALZ适配入口保留，但当前包没有这两个独立后端，会明确提示缺少组件。
RAR、ISO、CAB、DMG等仅可读取，不能用现有免费后端创建；未安装授权WinRAR。

7Z编码：LZMA2、LZMA、PPMd、Copy、BZip2、Deflate、Deflate64、FLZMA2、ZSTD、BROTLI、LZ4、LZ5、LIZARD。
ZIP编码：Deflate、Copy、Deflate64、BZip2、LZMA、PPMd、ZSTD、XZ；ZIPX使用ZIP结构与这些编码。
7Z加密：AES256、XChaCha20、XChaCha20-Poly1305、AXP、AXA、XAA；可加密文件名。
ZIP与媒体ZIP：WinZip AES256，Deflate写AE-2，其他编码写AE-1，保留编码/CRC并支持UTF-8密码。
ARC：0–9预设与内置方法；AES、Blowfish、Serpent、Twofish。
PEA：PCOMPRESS0–3和PeaZip提供的加密选项；HMAC只校验完整性，内容不加密。
ZPAQ：0–5；LPAQ：0–9；PAQ：0–8。
7Z过滤：off、BCJ、BCJ2、ARM、ARMT、ARM64、PPC、IA64、SPARC、RISCV、Delta、Swap2、Swap4。
可设置7Z编码质量、线程与字典；编码器支持的范围各不相同。高等级PAQ/ARC可能需要较大内存。

Steganographier MP4：完整视频后添加free原子，128字节随机填充后保存完整ZIP。
MP4 ZArchiver：ZIP放在ftyp后的free原子，同步调整视频偏移；PC支持stco升级为co64。
安卓遇到需要stco升级的大型封面会明确提示使用PC；已有co64及普通MP4支持流式复制。
Steganographier MKV：ZIP作为视频附件，保留视频轨道；安卓重建附件时去除旧SeekHead/Cues/CRC索引。
Apate MP4：保存并还原被面具替换的文件头，属于独立的格式伪装；不保证播放器能够播放。
前三种留空封面使用内置有效短视频；Apate留空用简易面具。密码加密用于内层ZIP。

“加密文件夹”将目录打包为加密7Z，密码必填，原目录保留。
分卷填100M、1G等，输出.ext.001/.002；全部卷放在同一目录，解压选择任意卷即可。
媒体分卷须先拼合才能播放；wushiZIP解压自动拼合。
自解压只创建单文件7Z，附加官方7-Zip ZS SFX模块；仅Windows运行，不组合分卷。
安卓可生成Windows自解压EXE，无法在安卓直接运行。
UPX仅压缩一个受支持的EXE/DLL/ELF，使用exact模式，不用于普通文件夹归档。
'''
guide='''wushiZIP 1.5.0 使用说明
Windows10/11，64位，内置运行环境。保留PC中的tools与licenses。
拖入文件点击“一键解压”。可选择统一密码、ENC独立密码、密码本和旧ZIP密码编码。
密码默认隐藏，点击显示密码查看；支持中文、日语等输入法，切换时保留内容与光标。
内层失败显示部分完成，成功内容与未解开的原文件保留；原输入不覆盖。
点击“压缩 / 加密”添加文件或文件夹，选择格式、编码、输出位置与密码。
高级选项提供加密算法、文件名加密、分卷、自解压、7Z质量、过滤、线程与字典。
“加密文件夹”选择目录，设置密码创建加密7Z。四种媒体模式分别选择，详见格式支持1.5.0.txt。
已有输出不覆盖；取消会清理本次未完成输出。

命令行：
wushiZIP.exe --compress "文件夹" --output "输出.7z" --format 7z --method ZSTD --codec-level 22
wushiZIP.exe --compress "文件夹" --output "分卷.7z" --format 7z --volume-size 100M
wushiZIP.exe --compress "文件夹" --output "自解压.exe" --format 7z --sfx --password-stdin
--compress可重复添加输入；--password-stdin读取密码，--report写不含密码的结果报告。
--encryption选加密；--no-encrypt-names关闭文件名加密；--filter/--threads/--dictionary设置7Z参数。
--cover选择对应MP4/MKV封面。格式ID见源代码/PC/CompressionEngine.cs及CompressionCatalog.cs。

密码本在PC/data，默认用Windows当前用户加密；升级不覆盖，日志不记录密码。
完整成功后才自动保存实际验证有效的非空密码，按密码文本去重。
管理密码本可添加、编辑、删除、导入、备份；加密备份需同一Windows用户恢复。
移动软件后重新运行安装右键菜单.cmd更新路径；Windows11入口在“显示更多选项”。
'''
android='''wushiZIP Android 1.5.0
Android8.0/API26及以上，ARM64。安装本目录APK，与旧版同签名，可覆盖升级。
添加文件/文件夹，或从文件管理器打开/分享；分卷须同时选全部卷。
压缩对话框支持编码、密码显示、加密算法、分卷与Windows自解压。
“加密文件夹”仅处理选中的系统目录，密码必填，不混入其他输入。
结果保留在应用内，可查看/分享，或用系统目录选择器导出。
ENC优先用独立密码；统一密码、独立密码与密码本均支持中文、日语等输入。
密码本用AndroidKeyStore加密；完整成功后才保存有效密码。
已验证Java主机核心、ARM64 PIE/16KiB、APK v2/v3和图标像素。
目前没有连接Android手机，界面、输入法、KeyStore和SAF授权尚未实机验证。
Windows自解压EXE只能在Windows运行。

'''+formats
source_readme='''wushiZIP 1.5.0 源代码
PC/是WPF与Windows核心；android/android/project/是Android界面及Java核心；icons/保留用户提供的图。
third-party/含PeaZip、ZPAQ、LPAQ、PAQ对应源码；android/android/native/与enc-src/含7-Zip ZS和SSE源码。
Windows运行python scripts/build/windows.py，需要.NET9 SDK与JDK，输出到上级缓存/构建。
Android运行android/android/build_android.py --sdk "SDK目录" --build-dir "新的空构建目录"。
需要API35、build-tools35.0.1、NDK r26b与JDK；附带Java依赖和ARM64原生后端。
修改后端可运行scripts/dependencies/修复PAQ组件.py 及android/android/build_extra_native.py。
签名材料独立保管，不在源码ZIP；沿用原签名须放回android/android/keys。
python scripts/release/打包版本.py --version 1.5.0 --build-dir "安卓构建目录" --pc-build-dir "PC发布目录"校验、安装本地成品、生成源码ZIP与SHA256。
tests/ 含Windows与Java主机回归及发布组件检查；结果在上级缓存/验证。
源码ZIP不含私有签名、密码本、用户数据、构建缓存或旧版本ZIP。
Windows自身MIT；Android和ENC依随附GPL-3.0；第三方许可分别保留。
老PAQ独占临时文件与64位编译修复保存在第三方源码和修复脚本中。
'''
formats += '\n1.5新增设置：\n压缩密码编码：ZIP/ZIPX及三种媒体ZIP、Apate内层ZIP可选。常用UTF-8、GBK、GB18030、Shift-JIS、Big5、UTF-16/32等均已回读验证；7Z/ENC使用固定表示。\n编码质量：ZSTD1–22、Brotli0–11、LZ4 1–12、LZ5 1–15、Lizard10–49（四模式各有子范围）、FLZMA2 0–10，其他标准编码0–9。\n字典：LZMA/LZMA2/PPMd 1–4095 MiB，FLZMA2 1–1024 MiB；0默认。其他编码采用固定字典。实际可用大小还取决于内存。\n固实：仅7Z提供，支持Auto、固实、非固实、大小值及输入总大小百分比。区别于分卷输出。\n改名：默认关闭，模板默认{}（），保留扩展名；密码占位符会将密码写入文件名，非法字符替换为_。\n'
guide += '\n' + updates + '\n命令行新增：--password-encoding gbk、--solid 20%、--rename-after、--rename-template "{}（）【】"、--rename-time-format "yyyyMMdd-HHmmss"。右键入口安装后对单个文件或文件夹生效；可在压缩窗口继续添加多个输入。\n'
android += '\n' + updates
source_readme += '\n新增代码：CompressionRules、ZipPasswordProbe、ArchiveRename、ProcessJob；Android有对应核心与管理窗口。PEA预检使用Bc Whirlpool及SSE依赖，对应许可位于third-party/BouncyCastleWhirlpool。\n'
for path,text in [('PC/更新说明1.5.0.txt',updates),('PC/格式支持1.5.0.txt',formats),('PC/使用说明.txt',guide),('安卓/安卓使用说明.txt',android),('源代码/PC/README-源码.txt',source_readme),('源代码/android/README.txt',android+'\n'+source_readme)]:
    target = source / Path(path).relative_to("源代码") if Path(path).parts[0] == "源代码" else workspace / path
    target.write_text(text,encoding='utf-8')
shutil.copy2(build/'project/assets/help.txt',source/'android/android/project/assets/help.txt')
licenses=workspace/'PC/licenses/PeaZip';licenses.mkdir(parents=True,exist_ok=True);shutil.copytree(workspace/'PC/tools/peazip/res/share/copying',licenses,dirs_exist_ok=True)
(licenses/'wushiZIP-修改说明.txt').write_text('PAQ8F/L/O/JD使用任务目录独占临时文件并修复Windows/ARM64编译；LPAQ5使用uintptr_t修复指针转换。ZPAQ使用官方7.15，原zpaqfranz.exe保留。UPX补齐官方5.3.1。对应源码和修复脚本位于源代码/third-party。\n',encoding='utf-8')
shutil.copytree(source/'third-party/BouncyCastleWhirlpool',workspace/'PC/licenses/BouncyCastleWhirlpool',dirs_exist_ok=True)
assert original_data==data_hashes()
records={'版本':version,'日期':'2026-12-16','验证':reports,'证书SHA256':certificate,'签名':'APK v2/v3通过，与旧版相同','Android实机验证':False,'PC可用创建格式':30,'Android可用创建格式':26,'缺少后端':['BALZ','QUAD'],'用户数据保持一致':True,'图标':'Windows保留提供ICO；Android五种密度与源PNG像素相同','GitHub问题':[{'编号':i,'本地修复已验证':True,'URL':'https://github.com/Wugitshi/wushiZIP/issues/'+str(i)} for i in range(1,7)]}
for path in ['缓存/验证/发布1.5.0报告.json','安卓/安卓验证报告.json']:(workspace/path).write_text(json.dumps(records,ensure_ascii=False,indent=2),encoding='utf-8')
def allowed(relative):
    if relative.parts[0] == 'artifacts':
        return False
    return not (relative.parts[:3]==('安卓','android','keys') or relative.name in {'安卓签名备份.zip','signing.json'} or relative.suffix.lower() in {'.p12','.jks','.keystore','.pyc','.o','.obj','.class','.apk','.zip'} or any(p in {'__pycache__','.git','.nuget','bin','obj','_o','_android_arm64'} for p in relative.parts))
archive_dir = source / 'artifacts/releases'
archive_dir.mkdir(parents=True, exist_ok=True)
archive = archive_dir / 'wushiZIP-1.5.0-源代码.zip'
with zipfile.ZipFile(archive,'w',zipfile.ZIP_DEFLATED,compresslevel=6) as zipped:
    for file in source.rglob('*'):
        relative=file.relative_to(source)
        if file.is_file() and allowed(relative):zipped.write(file,'wushiZIP-源代码/'+relative.as_posix())
with zipfile.ZipFile(archive) as zipped:
    assert zipped.testzip() is None
    assert not any('/keys/' in name or name.endswith(('.p12','.keystore','/signing.json')) or '安卓签名备份.zip' in name for name in zipped.namelist())
def checksum(folder,files):(folder/'SHA256SUMS.txt').write_text('\n'.join(digest(f)+'  '+f.relative_to(folder).as_posix() for f in sorted(files))+'\n',encoding='utf-8')
checksum(workspace/'安卓',(f for f in (workspace/'安卓').iterdir() if f.is_file() and f.name!='SHA256SUMS.txt'))
checksum(workspace/'PC',(f for f in (workspace/'PC').rglob('*') if f.is_file() and f.name!='SHA256SUMS.txt' and 'data' not in f.relative_to(workspace/'PC').parts))
checksum(workspace,[active,workspace/'PC/SHA256SUMS.txt',workspace/'安卓'/apk.name,workspace/'安卓/SHA256SUMS.txt',archive])
(workspace/'README.txt').write_text('wushiZIP 1.5.0\nPC/wushiZIP.exe：最新Windows程序，tools、licenses和原data同目录。\n安卓/wushiZIP-1.5.0-arm64.apk：最新Android安装包。\n源代码/：项目、图标、测试、第三方对应源码和源码ZIP。\n缓存/：构建、验证、组件下载和旧版本。\n本版新增大密码本加速、压缩密码编码、右键压缩、算法范围与固实设置、拖入文件、Delete移除、可选解压改名和密码本多选撤回；详见PC/更新说明1.5.0.txt和格式支持1.5.0.txt。\n',encoding='utf-8')
print('Packaged',version,'EXE bytes',active.stat().st_size,'APK bytes',apk.stat().st_size,'source bytes',archive.stat().st_size)
