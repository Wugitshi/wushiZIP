# wushiZIP

简体中文 · [English](README.en.md)

wushiZIP 是面向 Windows 和 Android 的压缩与解压工具。Apple 目录是跨端移植实验工程，见 [Apple 说明](Apple/README.md)。

## GitHub Actions

提交进入 GitHub 后，打开 **Actions → Build wushiZIP → Run workflow**。工作流也在推送到 `master` 或开启拉取请求时运行。Windows 作业先生成主程序和单文件安装器，并在隔离目录测试安装和升级。Android 作业随后生成对齐的 ARM64 未签名 APK。下载物在运行页面的 **Artifacts** 区域。

Windows 应用源码在 [PC](PC/)，安装器在 [installer](installer/)，Android 源码在 [android](android/)。历史发布入口保留在 [scripts/release](scripts/release/)，只有明确选定已有版本时才执行历史发布流程。

## 构建依赖

- **.NET** 依赖由 NuGet 还原。
- **归档后端**使用 [HatchZip](https://github.com/xevrion/hatchzip)。Windows 下载并校验固定版本的 CLI，Android 使用 Rust 和 NDK 从锁定源码编译 ARM64 原生库。
- **其余构建输入**由 GitHub Actions 准备，包括固定版本的 Windows 工具、从源码编译的 RHash，以及通过 `scripts/build/build-inputs.json` 锁定并按 SHA-256 校验的旧版 Java 和 Android 原生文件。

## 归档工具

本次更新加入归档浏览、选取文件提取、HatchZip 断点续解压和损坏 ZIP 的只读恢复。空间回收默认关闭，启用前请使用可恢复的副本验证。Android 的存储授权和原地截断仍需设备验证。

## 鸣谢

感谢这些开源项目的维护者和贡献者。wushiZIP 的归档处理、文件校验和格式兼容功能受益于他们的工作。

### 归档与校验

| 项目 | 在 wushiZIP 中的用途 |
| --- | --- |
| **[HatchZip](https://github.com/xevrion/hatchzip)** | 断点续解压与可选的空间回收 |
| **[7-Zip ZS](https://github.com/mcmilk/7-Zip-zstd)** | 压缩、解压和归档目录浏览 |
| **[PeaZip](https://github.com/peazip/PeaZip)** | 扩展压缩格式及配套后端 |
| **[Ratarmount](https://github.com/mxmlnkn/ratarmount)** | 为 TAR 系列归档建立索引，按需读取选中的文件 |
| **[RHash](https://github.com/rhash/RHash)** | Windows 端文件校验码计算 |

### 格式与桌面集成

| 项目 | 在 wushiZIP 中的用途 |
| --- | --- |
| **[SteganographierGUI](https://github.com/cenglin123/SteganographierGUI)** | 隐写文件的格式兼容参考 |
| **[Apate](https://github.com/rippod/apate)** | MP4 封装的格式兼容参考 |
| **[NanaZip](https://github.com/M2Team/NanaZip)** | Windows 文件管理器和右键菜单的兼容参考 |

随附组件的来源与许可证可在 [第三方目录](third-party/) 和各组件目录中查看。
