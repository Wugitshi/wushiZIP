<<<<<<< HEAD
wushiZIP 1.7.0 源代码

PC/：WPF 主程序、压缩/解压、校验码、右键菜单和正式安装器。
PC安装器/：WinForms 安装向导源码，包含安装、卸载、快捷方式和当前用户右键菜单注册。
安卓/android/project/：Android 界面及 Java 核心；android/native/ 和 enc-src/：本地后端源码。
Apple/：跨端移植实验工程与构建说明。
第三方/：随附后端对应源码与许可。图标/：用户提供的 Windows 与 Android 图标。

Windows 构建：需要 .NET 9 SDK，运行 构建PC.ps1；输出写入上级缓存目录。
PC 安装器构建：使用 .NET 9 或更新 SDK，运行 创建PC安装程序.ps1；需还原对应的 win-x64 运行时包。安装器以 self-contained + PublishSingleFile 发布，内嵌 PC 目录中除用户 data、旧安装器和校验清单以外的程序文件。最终只交付一个 EXE，无外部 DLL 或运行时要求。离线可用 -PackageCache 和 -RestoreSource 指定已有 NuGet 包。
Android 构建：运行 安卓/android/build_android.py --sdk "SDK目录" --build-dir "新的空目录"，需要 API35、Build Tools 35.0.1 和 JDK。

源码 ZIP 不包含签名材料、密码本、用户数据、APK、构建缓存或 bin/obj。沿用 Android 原签名须单独配置 keys。完整功能需要发布包中的 PC/tools、licenses 和测试组件。

1.7.0 包含 Android 快速校验码、ENC SSE v3/v4 与 Paranoia 编码、正式 PC 安装向导，以及 1.6.0 之后的右键菜单、密码本、分卷和压缩功能更新。
=======
一键解压MP4，ENC等等文件的解压软件。可以自动识别文件加密自动解压。

支持贯穿压缩包，比如压缩包有ENC+mp4加密则可以一同解压，直接解压到最后一层。

支持多种编码的密码，解决特殊编码的问题。

密码本功能可以将常用的密码快速对照解压。

还可以右键添加到菜单，要解压文件只需要对着文件右键就可以快速打开。

win+安卓双端支持，解决安卓找不到好的解压软件问题

融合隐写者，Apate,ENC 解密。

常见的解压格式+编码支持高达100+！！！

有问题可随时反馈，也可以对工具进行修改，好的修改可以合并~

特别鸣谢：

https://github.com/mcmilk/7-Zip-zstd

https://github.com/peazip/PeaZip

https://github.com/cenglin123/SteganographierGUI

https://github.com/rippod/apate

https://github.com/M2Team/NanaZip

及ENC解密工具等
>>>>>>> fbb7ec72b6235b7111aedcb93adf79327d7a8dee
