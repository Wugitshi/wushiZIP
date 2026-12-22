param(
    [string]$InstallOutput = '',
    [string]$PackageCache = '',
    [string]$RestoreSource = ''
)

$ErrorActionPreference = 'Stop'
$sourceRoot = $PSScriptRoot
$workspaceRoot = Split-Path -Parent $sourceRoot
$cacheRoot = Join-Path $workspaceRoot '缓存/构建/PC真实安装程序'
$pcRoot = Join-Path $workspaceRoot 'PC'
$installerProject = Join-Path (Join-Path $sourceRoot 'PC安装器') 'Setup.csproj'
$uninstallerSource = Join-Path (Join-Path $sourceRoot 'PC安装器') 'LegacyUninstaller.cs'
$frameworkCompiler = Join-Path $env:WINDIR 'Microsoft.NET/Framework64/v4.0.30319/csc.exe'
if (-not $InstallOutput) { $InstallOutput = Join-Path $pcRoot 'wushiZIP-安装程序.exe' }

foreach ($required in @($installerProject, $uninstallerSource, $frameworkCompiler, (Join-Path $pcRoot 'wushiZIP.exe'))) {
    if (-not (Test-Path -LiteralPath $required -PathType Leaf)) { throw "缺少构建文件：$required" }
}
New-Item -ItemType Directory -Path $cacheRoot -Force | Out-Null
$stage = Join-Path $cacheRoot ('Payload-' + [Guid]::NewGuid().ToString('N'))
$payload = Join-Path $cacheRoot ('Payload-' + [Guid]::NewGuid().ToString('N') + '.zip')
$publish = Join-Path $cacheRoot ('Publish-' + [Guid]::NewGuid().ToString('N'))
$obj = Join-Path $cacheRoot ('Obj-' + [Guid]::NewGuid().ToString('N'))
$legacyUninstaller = Join-Path $cacheRoot ('LegacyUninstaller-' + [Guid]::NewGuid().ToString('N') + '.exe')
$cachePrefix = [IO.Path]::GetFullPath($cacheRoot).TrimEnd([IO.Path]::DirectorySeparatorChar) + [IO.Path]::DirectorySeparatorChar
foreach ($path in @($stage, $payload, $publish, $obj, $legacyUninstaller)) {
    if (-not [IO.Path]::GetFullPath($path).StartsWith($cachePrefix, [StringComparison]::OrdinalIgnoreCase)) { throw '构建临时文件路径越出了缓存目录。' }
}

try {
    & $frameworkCompiler /nologo /target:winexe /optimize+ /reference:System.Windows.Forms.dll /reference:System.Core.dll /out:$legacyUninstaller $uninstallerSource
    if ($LASTEXITCODE -ne 0) { throw "卸载程序构建失败，csc 退出码：$LASTEXITCODE" }
    Copy-Item -LiteralPath $legacyUninstaller -Destination (Join-Path $pcRoot 'wushiZIP-卸载程序.exe') -Force
    New-Item -ItemType Directory -Path $stage -Force | Out-Null
    Get-ChildItem -LiteralPath $pcRoot -Force | Where-Object { $_.Name -notin @('data', 'wushiZIP-安装程序.exe', 'wushiZIP-Setup.dll', 'wushiZIP-Setup.deps.json', 'wushiZIP-Setup.runtimeconfig.json', 'SHA256SUMS.txt') } | ForEach-Object {
        Copy-Item -LiteralPath $_.FullName -Destination (Join-Path $stage $_.Name) -Recurse -Force
    }
    if (Test-Path -LiteralPath (Join-Path $stage 'data')) { throw '安装包暂存目录意外包含 data 用户数据。' }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    [IO.Compression.ZipFile]::CreateFromDirectory($stage, $payload, [IO.Compression.CompressionLevel]::Optimal, $false)

    $arguments = @(
        'publish', $installerProject,
        '--configuration', 'Release',
        '--output', $publish,
        "-p:InstallerPayload=$payload",
        "-p:BaseIntermediateOutputPath=$obj/",
        '-p:RestoreIgnoreFailedSources=true',
        '-p:NuGetAudit=false',
        '-p:UseAppHost=true',
        '-p:DebugType=None'
    )
    if ($PackageCache) { $arguments += "-p:RestorePackagesPath=$([IO.Path]::GetFullPath($PackageCache))" }
    if ($RestoreSource) { $arguments += "-p:RestoreSources=$RestoreSource" }
    & dotnet @arguments
    if ($LASTEXITCODE -ne 0) { throw "真实安装程序构建失败，dotnet 退出码：$LASTEXITCODE" }
    $builtSetup = Join-Path $publish 'wushiZIP-Setup.exe'
    if (-not (Test-Path -LiteralPath $builtSetup -PathType Leaf)) { throw '没有找到带安装向导的 Setup.exe。' }
    $destination = [IO.Path]::GetFullPath($InstallOutput)
    $destinationRoot = Split-Path -Parent $destination
    New-Item -ItemType Directory -Path $destinationRoot -Force | Out-Null
    $externalFiles = @(Get-ChildItem -LiteralPath $publish -File | Where-Object { $_.Name -ne 'wushiZIP-Setup.exe' })
    if ($externalFiles.Count -ne 0) { throw ('单文件安装程序仍包含外部依赖：' + ($externalFiles.Name -join ', ')) }
    $temporaryOutput = Join-Path $destinationRoot ('wushiZIP-Setup-' + [Guid]::NewGuid().ToString('N') + '.exe')
    Copy-Item -LiteralPath $builtSetup -Destination $temporaryOutput -Force
    Move-Item -LiteralPath $temporaryOutput -Destination $destination -Force
    Write-Output "已生成内含全部程序文件和 .NET 运行时的单文件安装程序：$destination"
} finally {
    foreach ($path in @($stage, $payload, $publish, $obj, $legacyUninstaller)) {
        if (Test-Path -LiteralPath $path) { Remove-Item -LiteralPath $path -Recurse -Force }
    }
}
