wushiZIP 源码

WushiZip.csproj：.NET 9 WPF 项目。
MainWindow.xaml / .xaml.cs：中文界面、文件队列、密码本、取消和右键菜单。
Engine.cs：自动识别、7-Zip 解压、MP4/MKV 提取、ENC 解密和内层递归。
ZipAuthentication.cs：ZIP AES 完整性验证和 CRC 校验。
App.xaml.cs：图形入口及本地命令行。
bridge/EncBridge.java：直接调用原始 Paranoia 的文件解密接口，密码通过标准输入传递。

构建：安装 .NET 9 SDK 后，在此目录运行“构建.ps1”；项目依赖 SharpCompress 0.39.0。
tools 和 licenses 来自成品的上级目录，构建脚本会复制到新的“重新构建”目录。
修改 ENC 桥接时，使用 JDK 17 或更高版本编译：
javac --release 17 -encoding UTF-8 -cp "..\tools\enc\paranoia\app\pfte.jar" -d bridge\classes bridge\EncBridge.java
jar --create --file "..\tools\enc\EncBridge.jar" -C bridge\classes .

原始 Paranoia 算法代码未改动，运行时单文件单进程；完成后清理密钥并退出，避免其后台线程阻塞批量处理。
SharpCompress 用于 7-Zip 无法处理的 UTF-8 ZIP 密码；字节解码器验证 AES MAC，库回退前独立验证。
主程序和第三方组件之间使用参数化的本地进程调用，不执行压缩包内的程序。

1.2.1 成功密码自动保存
SuccessfulPasswordLearner.cs：成功密码按文本去重、跨进程串行合并、保留原记录和保存方式。
Engine.cs：ZIP/7z/RAR/ENC 实际密码验证、多层收集，失败或取消清空。
PasswordBook.cs：自动合并保留全部既有条目，继续采用原子保存与备份。
MainWindow.xaml / .cs、App.xaml.cs：界面、右键快捷任务及命令行接入；支持关闭自动保存。

1.2.2 大型 MP4 隐写 ZIP 性能修复
ZipDirectory.cs：校验 ZIP/ZIP64 中央目录，识别媒体前缀和至多 1 MiB 尾部附加数据。
AesZipDecoder.cs：使用有界流读取隐写 ZIP；加密存储条目一次读写完成解密、MAC 和 CRC 校验。
ZipAuthentication.cs：CRC 使用 slicing-by-8 表查找，避免逐位计算；AES 解码成功路径不重复扫描数据。
Engine.cs：密码校验明确失败后跳过重复的本机解压；其他压缩方法仍可回退至 7-Zip。
MainWindow.xaml.cs：解密和校验显示百分比，无百分比阶段显示动态进度。
回归测试：dotnet run --project ..\验证\回归测试\Regression.csproj -c Release。

1.2.3 显示密码与多语言输入
PasswordInput.cs：统一输入控件，使用 TextBox 保留原生 IME/Unicode 编辑；隐藏时绘制圆点，不改写原文。
统一密码、ENC 独立密码、密码本编辑框均支持显示/隐藏；选择范围和密码保持不变。
回归覆盖中文、日文、韩文、俄文、阿拉伯文、组合字符、emoji，以及 GBK、Shift-JIS 密码字节。
