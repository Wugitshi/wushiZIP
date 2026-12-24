wushiZIP 1.7.1 PC 源代码
PC/：WPF与Windows核心。android/android/project/：Android界面及Java核心。icons/：用户提供原图。
third-party/、android/android/native/和enc-src/：随附后端对应源码与许可。
以仓库根目录为工作目录。GitHub Actions 是统一构建入口，依赖与产物写入已忽略的 artifacts/。
Windows：.NET9 SDK、JDK；从仓库根目录运行 python scripts/build/windows.py，详细构建条件和产物路径见根目录 README.md。
PC 端已接入 NanaZip 兼容层：使用随包的 7-Zip ZS 后端和 7zFM 文件管理器，提供 NanaZip 兼容文件管理器打开、压缩包完整性测试以及统一的 wushiZIP 右键子菜单。级联菜单使用 SubCommands 空字符串与本地 shell 子项，主项不含启动命令；每次安装前会删除旧版 wushiZIP 注册项后重新创建。启动与注册错误写入本地日志。未复制 NanaZip 的 Windows UI；许可说明见 PC/licenses/NanaZip-Notice.txt。
PC 端校验码工具合并 7-Zip ZS、LibRHash、NanaZip 与 PeaZip 的算法集，支持 CRC、Adler、MD、SHA/SHAKE、BLAKE、XXH、GOST、Tiger/TTH、ED2K/AICH/BTIH、EDON-R、HAS-160、Snefru、Whirlpool 与 SM3 等 54 种校验算法。可直接在结果窗口查看、复制算法值而不生成校验码文件，也可生成及验证清单。右键菜单“快速查看校验码”默认计算 SHA-256 并打开结果窗口。SHAKE 提供固定 256/512 bit 输出，CRC16 使用 PeaZip 对应的 XMODEM 参数，CRC24 使用 OpenPGP 参数。LibRHash 源码及 BSD Zero Clause 许可位于 PC/third_party/RHash，Windows x64 原生库随发布包放在 PC/tools/checksum。SteganographierGUI 的哈希修改与 Apate 的 MP4 伪装/解密流程没有额外可选校验码算法。
Windows 构建脚本准备归档后端并复制到应用 tools/，SharpCompress 通过 NuGet 还原。主程序位于 artifacts/windows/app/，单文件安装器位于 artifacts/windows/installer/。
Android：运行android/android/build_android.py --sdk "SDK目录" --build-dir "新的空目录" --hatchzip-library "ARM64 JNI 库路径"，需要API35/build-tools35.0.1/JDK。
源码保留原生后端和测试；JAR、ARM64 库等依赖由 scripts/build/restore_inputs.py 与原生构建步骤准备。SDK、NDK 和 JDK 由 GitHub Actions 安装。
修改后端时使用对应build_native.py/build_extra_native.py。沿用原签名需单独配置keys；源码ZIP不包含签名材料或密码本。
旧版本发布及验收流程保存在 Git 历史标签中；1.7.0 标签含早期发布脚本。当前安装器由 scripts/build/windows.py 一并构建。
tests/ 保留当前 PC、Java 主机与 UI 回归。当前云端安装器和归档后端检查结果写入 artifacts/。
Android尚未手机实机验证。独立hash加密、BALZ/QUAD后端未提供；RAR/ISO/CAB等保持只读。
