# wushiZIP Apple 端

Apple 端采用 .NET MAUI 单项目，目标为 iOS 和 Mac Catalyst；共享归档代码位于 WushiZip.Core，UI 和 Apple 文件导入/分享接口位于 WushiZip.App，并复用用户选定的应用图标。PC 版 WPF 和现有 Java/Windows 子进程后端没有被直接复用。构建中间文件和输出统一写入仓库根目录的 缓存/构建/Apple。

## 当前可用范围

- 从系统文件选择器导入文件。
- 创建 ZIP、TAR、TAR.GZ、TAR.BZ2。
- 解压 ZIP、TAR、TAR.GZ、7Z、RAR、TAR.BZ2、TAR.XZ、TAR.LZip，以及 GZip、BZip2、XZ、LZip 单文件流格式。
- 加密的 7Z/RAR 可在解压密码框输入密码（支持系统键盘提供的多语言字符）；ZIP 加密暂未开放。解压仍会拒绝目录穿越路径、符号链接及超过 50 GiB 的输出；条目数上限为 100,000。
- 压缩和解压都有进度显示与取消按钮；结果保存在应用沙盒中，可通过系统分享面板导出。

共享核心通过 .NET 9 兼容构建及样例往返验证了 ZIP/TAR/TAR.GZ、7Z、GZip、BZip2、XZ 和 TAR.BZ2；带文件名加密和中文密码的 7Z 样例也已解压并核对内容。Apple 应用目标为 .NET 11 / .NET MAUI 11。iOS 和 Mac Catalyst 原生构建仍需在配置了 Xcode 的 macOS 环境执行。

当前 Apple 版创建支持 ZIP、TAR、TAR.GZ、TAR.BZ2；7Z、RAR 和其他新增格式目前只支持解压。ZIP 加密、加密压缩包创建、密码本、ENC、媒体容器、分卷及自解压尚未接入。SharpCompress 负责 Apple 端的托管格式读写；PC 版调用的 Windows 7-Zip/Java/PeaZip 后端不能在 iOS 上运行。

## 构建

需要 .NET 11 SDK 11.0.101、.NET MAUI 11.0.20、iOS 与 Mac Catalyst workloads、Xcode 27 和 Apple SDK。iOS/Mac Catalyst 原生构建需要 macOS；GitHub Actions 工作流在 xcode-27 runner 上构建 iOS Simulator 与 Mac Catalyst 未签名 app bundle。

Windows 可完成 Apple 目标的托管代码编译检查；`dotnet build`/`dotnet publish` 可以生成平台目标 DLL、依赖及运行时支持文件，但不会生成可安装的 `.app` 或 `.ipa`。本机验证结果也确认 Windows 没有 `xcodebuild`/`xcrun`，因此最终 Apple SDK 链接和 app bundle 生成必须在 macOS/Xcode 环境完成。

构建命令示例：

    cd 源代码/Apple
    dotnet workload install maui-ios maui-maccatalyst
    dotnet restore 'WushiZip.App/WushiZip.App.csproj'
    dotnet build 'WushiZip.App/WushiZip.App.csproj' -c Release -f net11.0-ios -p:RuntimeIdentifier=iossimulator-arm64 -p:EnableCodeSigning=false
    dotnet build 'WushiZip.App/WushiZip.App.csproj' -c Release -f net11.0-maccatalyst -p:RuntimeIdentifier=maccatalyst-arm64 -p:EnableCodeSigning=false

安装到 iPhone/iPad、TestFlight 或分发签名版 Mac app 需要 Apple 开发者证书与 provisioning profile；本工作流只生成未签名构建产物。
