param([switch]$SkipPublish)
$ErrorActionPreference='Stop'
$workspaceRoot=Split-Path -Parent $PSScriptRoot
$cache=Join-Path $workspaceRoot '缓存\构建'
$javaBin=if($env:JAVA_HOME){Join-Path $env:JAVA_HOME 'bin'}else{'C:\Program Files\Java\jdk-25.0.2\bin'}
$classes=Join-Path $cache 'ZipEncoder'
New-Item -ItemType Directory -Path $classes -Force | Out-Null
& (Join-Path $javaBin 'javac.exe') --release 8 -Xlint:-options -encoding UTF-8 -cp (Join-Path $PSScriptRoot '安卓\android\project\libs\enc-core.jar') -d $classes (Join-Path $PSScriptRoot '安卓\android\project\src\com\wushizip\core\ZipEncoder.java') (Join-Path $PSScriptRoot '安卓\android\project\src\com\wushizip\core\ZipDirectory.java') (Join-Path $PSScriptRoot '安卓\android\project\src\com\wushizip\core\ZipTranscoder.java') (Join-Path $PSScriptRoot '安卓\android\project\src\com\wushizip\core\PeaPasswordProbe.java') (Join-Path $PSScriptRoot '安卓\android\project\src\sse\org\bouncycastle\crypto\digests\WhirlpoolDigest.java')
if($LASTEXITCODE){throw 'ZIP 写入器编译失败'}
$jar=Join-Path $cache 'ZipEncoder.jar'
& (Join-Path $javaBin 'jar.exe') cf $jar -C $classes .
if($LASTEXITCODE){throw 'ZIP 写入器打包失败'}
Copy-Item -LiteralPath $jar -Destination (Join-Path $workspaceRoot 'PC\tools\enc\ZipEncoder.jar') -Force
Copy-Item -LiteralPath (Join-Path $PSScriptRoot '安卓\android\project\libs\enc-core.jar') -Destination (Join-Path $workspaceRoot 'PC\tools\enc\enc-core.jar') -Force
if($SkipPublish){return}
$project=Join-Path $PSScriptRoot 'PC\WushiZip.csproj'
dotnet restore $project -r win-x64 -p:NuGetAudit=false --packages (Join-Path $env:USERPROFILE '.nuget\packages') --ignore-failed-sources
if($LASTEXITCODE){throw '.NET 依赖还原失败'}
dotnet publish $project -c Release -r win-x64 --self-contained true -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=true -p:EnableCompressionInSingleFile=true -p:NuGetAudit=false --no-restore -o (Join-Path $cache 'PC发布')
if($LASTEXITCODE){throw 'Windows 发布失败'}
Write-Output ('生成完成：'+(Join-Path $cache 'PC发布\wushiZIP.exe'))
