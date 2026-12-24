Windows 右键菜单回归

dotnet run --project 源代码/tests/右键菜单/ShellMenu.csproj -c Release -- 缓存/验证/右键菜单隔离验收

使用 RegLoadAppKey 创建私有测试 hive，仅在本测试进程内将 HKCU 重定向至该文件。不会修改交互用户的菜单。
验证文件与文件夹注册、每条启动命令、重复安装、旧版错误结构迁移以及移除。
调用 Windows SHCreateDefaultContextMenu / IContextMenu 检查 Shell 实际构造的菜单：文件有 7 条子项，文件夹有压缩子项。
回归同时重现旧版父项被 Shell 当作普通命令的问题，再验证重新安装后恢复级联。
测试不显示菜单；结果写入输出目录 registry-test.json。可在输出目录参数后再传入已安装的 wushiZIP.exe 路径，验证 Shell 调用快速校验命令并收到成功报告，不生成校验清单。实际资源管理器点击行为仍需桌面验收。
