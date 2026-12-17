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
