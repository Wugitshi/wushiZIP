wushiZIP Android 1.6.0
Android8.0/API26以上、ARM64；原签名可覆盖升级。
添加文件/文件夹，或从系统文件管理器分享。任务可设置单独统一密码与ENC密码，空值回退到全局/密码本。
同批同名分卷可自动配对；后续卷如payload.zip.002.enc可使用各自单独密码预解密匹配。须保留同名卷号关系并连续加入，不保证任意改名或其他封装组合。
可选只保留最终结果及完整成功后删除原件（慎用），默认关闭。系统来源删除需要写权限，失败保留并提示。
结果保留在应用内，可查看、分享或导出到所选系统目录。
未连接手机实机验证，输入法、KeyStore、SAF授权与不同系统文件管理器需实机确认。
wushiZIP 1.6.0 · 2026-12-15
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

wushiZIP 1.6.0 格式支持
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

分卷填100M、1G等，输出.ext.001/.002；全部卷放在同一目录，解压选择任意卷即可。
媒体分卷须先拼合才能播放；wushiZIP解压自动拼合。
自解压只创建单文件7Z，附加官方7-Zip ZS SFX模块；仅Windows运行，不组合分卷。
安卓可生成Windows自解压EXE，无法在安卓直接运行。
UPX仅压缩一个受支持的EXE/DLL/ELF，使用exact模式，不用于普通文件夹归档。

1.5新增设置：
压缩密码编码：ZIP/ZIPX及三种媒体ZIP、Apate内层ZIP可选。常用UTF-8、GBK、GB18030、Shift-JIS、Big5、UTF-16/32等均已回读验证；7Z/ENC使用固定表示。
编码质量：ZSTD1–22、Brotli0–11、LZ4 1–12、LZ5 1–15、Lizard10–49（四模式各有子范围）、FLZMA2 0–10，其他标准编码0–9。
字典：LZMA/LZMA2/PPMd 1–4095 MiB，FLZMA2 1–1024 MiB；0默认。其他编码采用固定字典。实际可用大小还取决于内存。
固实：仅7Z提供，支持Auto、固实、非固实、大小值及输入总大小百分比。区别于分卷输出。
改名：默认关闭，模板默认{}（），保留扩展名；密码占位符会将密码写入文件名，非法字符替换为_。

1.6：7Z加密文件头整体保护文件名、目录及头部元数据，无独立hash加密开关；压缩设置按实际能力显示。

wushiZIP 1.6.0 源代码
PC/：WPF与Windows核心。安卓/android/project/：Android界面及Java核心。图标/：用户提供原图。
第三方/、安卓/android/native/和enc-src/：随附后端对应源码与许可。
解压源码ZIP后，将顶层wushiZIP-源代码目录命名为“源代码”，与成品PC目录并列；构建脚本依赖此布局，缓存写入上级“缓存”目录。
Windows：.NET9 SDK、JDK；运行构建PC.ps1，构建输出放到上级缓存目录。
完整功能与回归依赖配套PC/tools后端及媒体样例；请保留发布包中的PC目录。SharpCompress通过NuGet还原，离线需另备NuGet缓存。
Android：运行安卓/android/build_android.py --sdk "SDK目录" --build-dir "新的空目录"，需要API35/build-tools35.0.1/JDK。
源码包含Android JAR依赖、ARM64后端、原生后端源码、测试及Directory.Build.props；Android SDK/NDK和.NET SDK需自行安装。部分原生重建脚本的NDK路径需按本机位置调整。
修改后端时使用对应build_native.py/build_extra_native.py。沿用原签名需单独配置keys；源码ZIP不包含签名材料或密码本。
发布1.6.0.py --build-dir "安卓构建目录" --pc-build-dir "PC发布目录"会校验新回归、证书、图标及用户数据并本地交付。
测试/含PC、Java主机、UI及密码性能验证；结果位于上级缓存/验证/1.6.0及安卓1.6.0。
Android尚未手机实机验证。独立hash加密、BALZ/QUAD后端未提供；RAR/ISO/CAB等保持只读。
