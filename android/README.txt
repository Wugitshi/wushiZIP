wushiZIP Android 1.7.0 使用说明

系统要求：Android 8.0 / API 26 以上，ARM64。APK 沿用原签名，可覆盖安装旧版。

主要功能
1. 添加文件或文件夹，或从系统文件管理器分享给 wushiZIP。解压结果保存到系统目录；未设置位置时，优先使用已获写入授权的来源文件夹，否则在解压前提示选择输出文件夹。
2. 快速校验码：选中文件后点“快速查看校验码”，直接流式计算并显示 CRC-32、CRC-64/ECMA-182、MD5、SHA-1、SHA-256、SHA-512、SHA3-256、SHA3-512、BLAKE2b-256、BLAKE2b-512、BLAKE3，不创建校验码文件。
3. ENC：支持 SSE v2、v3、v4 解密；创建 ENC 时支持 SSE v3/v4 与 Paranoia 算法。SSE v3 保持旧版兼容，SSE v4 使用 BLAKE3 完整性认证。
4. 任务可设置单独统一密码和 ENC 密码；空值回退到全局密码及密码本。密码支持中文、日语等 Unicode 输入。
5. 同批同名连续分卷自动配对。ENC 解出的首卷可以匹配原始后续卷，或本批选择的后续 ENC 卷；后续卷可以使用各自密码。须保留同名和卷号关系。
6. 可选只保留最终结果，以及完整成功后删除原文件（慎用）。两项默认关闭；失败、取消、缺卷或中间层未完整展开时保留来源和中间文件。
7. 结果成功保存到系统目录后，自动清理应用内临时副本，并移除已完整解压的待处理项（包括同组分卷）。移除待处理项不会删除原压缩包；只有主动开启“删除原文件”才会尝试删除来源。部分完成、失败或取消的任务会继续保留。
8. 导出失败时保留应用内结果。点“选择输出目录”或“查看结果 → 将应用内结果导出到系统目录”可补导出，不必重新解压。旧版留在应用内的结果也可按此方式导出，成功后清理副本。
9. “查看结果”和“分享结果”可直接使用已保存到系统目录的文件；也可从系统文件管理器打开所选输出目录。

ENC 兼容说明
本版本参考了用户提供的 ZArchiver 与 ENC 应用的格式行为，用于兼容性设计；没有把第三方 APK 或闭源代码打包进 wushiZIP。不同应用的私有变体、错误密码和损坏卷仍可能无法互操作。

构建与验证
从仓库根目录运行 python android/android/build_android.py --sdk "SDK目录" --build-dir "新的空目录" --hatchzip-library "ARM64 JNI 库路径"，需要 Android API 35、Build Tools 35.0.1 和 JDK。
作者交付时的验证记录：1.7.0 版本名，内部版本号 171，沿用原签名。结果输出专项主机回归 16/16 通过，覆盖实际 ZIP 解压、分卷、中文/日文目录、导出中断、空间不足、写入不完整、重试和列表移除；APK 完成编译、签名、zipalign、badging 检查。
未连接 Android 实机验证，SAF 授权、KeyStore、输入法和不同文件管理器行为需在实机确认。此前版本的其他验证记录见安卓验证报告.json，本次未重新运行。

wushiZIP 1.7.0 源代码

PC/：WPF 主程序、压缩/解压、校验码、右键菜单和正式安装器。
installer/：WinForms 安装向导源码，包含安装、卸载、快捷方式和当前用户右键菜单注册。
android/android/project/：Android 界面及 Java 核心；android/native/ 和 enc-src/：本地后端源码。
Apple/：跨端移植实验工程与构建说明。
third-party/：随附后端对应源码与许可。icons/：用户提供的 Windows 与 Android 图标。

当前构建与版本
GitHub Actions 的 Build wushiZIP 工作流同时构建所有平台。Android 所需 API 35、Build Tools 35.0.1、NDK 和 JDK 由工作流配置；依赖下载后进行固定哈希校验，HatchZip ARM64 库从固定源码编译。
master 构建使用 android-release 环境中的密钥、别名和密码为 APK 签名，并验证公开证书 SHA-256 指纹。PR 构建未签名 APK。个人 fork 的环境配置需要独立设置。
Windows 主程序及单文件安装器由 python scripts/build/windows.py 生成，输出在 artifacts/windows/。Android 输出在 artifacts/android/，所有平台成功后生成全平台合集。
历史发布脚本与验收代码在 Git 标签中查阅，1.7.0 标签保存作者的原始目录布局及早期发布流程。当前源码中的 native/、enc-src/ 和 third-party/ 保留后端源码与许可；二进制依赖由云端恢复。
