# wushiZIP

wushiZIP 是面向 Windows 和 Android 的压缩与解压工具。Apple 目录是跨端移植实验工程，见 [Apple 说明](Apple/README.md)。

## GitHub Actions

提交进入 GitHub 后，打开 **Actions → Build wushiZIP → Run workflow**。工作流也在推送到 `master` 或开启拉取请求时运行。Windows 作业先生成主程序和单文件安装器，并在隔离目录测试安装和升级。Android 作业随后生成对齐的 ARM64 未签名 APK。下载物在运行页面的 **Artifacts** 区域。

Windows 应用源码在 [PC](PC/)，安装器在 [installer](installer/)，Android 源码在 [android](android/)。历史发布入口保留在 [scripts/release](scripts/release/)，只有明确选定已有版本时才执行历史发布流程。

## 构建依赖

.NET 包由 NuGet 还原。GitHub Actions 安装 SDK 与工具链，下载固定版本的 Windows 工具，编译 RHash 和 Android HatchZip。旧 Java 和 Android 原生构建输入由 `scripts/build/build-inputs.json` 锁定到历史提交，并在构建前按 SHA-256 校验后恢复。第三方源码、许可证、图标及回归样本随源码保留。

## 归档工具

本次更新加入归档浏览、选取文件提取、HatchZip 断点续解压和损坏 ZIP 的只读恢复。空间回收默认关闭，启用前请使用可恢复的副本验证。Android 的存储授权和原地截断仍需设备验证。

## 鸣谢

[7-Zip ZS](https://github.com/mcmilk/7-Zip-zstd)、[PeaZip](https://github.com/peazip/PeaZip)、[SteganographierGUI](https://github.com/cenglin123/SteganographierGUI)、[Apate](https://github.com/rippod/apate) 和 [NanaZip](https://github.com/M2Team/NanaZip) 等项目。随附组件的源码与许可见各组件目录。
