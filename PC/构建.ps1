$ErrorActionPreference = 'Stop'
$sourcePath = $PSScriptRoot
$packageRoot = Split-Path -Parent $sourcePath
$publishPath = Join-Path $packageRoot '重新构建'
dotnet publish (Join-Path $sourcePath 'WushiZip.csproj') -c Release -r win-x64 --self-contained true -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=true -p:EnableCompressionInSingleFile=true -o $publishPath
if ($LASTEXITCODE -ne 0) { throw '构建失败。需要 .NET 9 SDK 和 NuGet 网络连接。' }
foreach ($folder in @('tools', 'licenses')) {
    Copy-Item -LiteralPath (Join-Path $packageRoot $folder) -Destination $publishPath -Recurse -Force
}
Copy-Item -LiteralPath (Join-Path $packageRoot '使用说明.txt') -Destination $publishPath -Force
Write-Host ('构建完成：' + $publishPath)
