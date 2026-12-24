param(
    [Parameter(Mandatory=$true)][string]$Installer,
    [Parameter(Mandatory=$true)][string]$PcDirectory,
    [Parameter(Mandatory=$true)][string]$TestDirectory
)
$ErrorActionPreference='Stop'
$Installer=[IO.Path]::GetFullPath($Installer)
$PcDirectory=[IO.Path]::GetFullPath($PcDirectory)
$TestDirectory=[IO.Path]::GetFullPath($TestDirectory)
if (Test-Path -LiteralPath $TestDirectory) { throw '验收目录必须是一个尚不存在的新目录。' }
$single=Join-Path $TestDirectory '只有一个安装EXE'
$target=Join-Path $TestDirectory '全新安装目录'
New-Item -ItemType Directory -Path $single -Force | Out-Null
$setup=Join-Path $single '安装.exe'
Copy-Item -LiteralPath $Installer -Destination $setup

function Run-Checked([string]$Executable,[string[]]$Arguments) {
    $start=[Diagnostics.ProcessStartInfo]::new($Executable)
    $start.UseShellExecute=$false
    $start.CreateNoWindow=$true
    $start.WorkingDirectory=$single
    $start.Environment['DOTNET_ROOT']=Join-Path $TestDirectory '没有外部运行时'
    $start.Environment['DOTNET_ROOT_X64']=$start.Environment['DOTNET_ROOT']
    $start.Environment['DOTNET_MULTILEVEL_LOOKUP']='0'
    foreach ($argument in $Arguments) { $start.ArgumentList.Add($argument) }
    $process=[Diagnostics.Process]::Start($start)
    try {
        if (-not $process.WaitForExit(60000)) { $process.Kill($true); throw '测试进程超时。' }
        if ($process.ExitCode -ne 0) { throw ('测试进程失败，退出码：'+$process.ExitCode) }
    } finally { $process.Dispose() }
}

$installReport=Join-Path $TestDirectory '安装报告.json'
$arguments=@('--install-to',$target,'--no-shell','--no-start-menu','--no-desktop','--no-uninstall-entry','--report',$installReport)
Run-Checked $setup $arguments
$installed=Get-Content -LiteralPath $installReport -Raw | ConvertFrom-Json
if (-not $installed.Success) { throw '安装报告未成功。' }
$files=@(Get-Content -LiteralPath (Join-Path $target 'wushiZIP-install-manifest.txt'))
$different=@()
foreach ($relative in $files) {
    $source=Join-Path $PcDirectory $relative
    $destination=Join-Path $target $relative
    if (-not (Test-Path -LiteralPath $destination -PathType Leaf)) { $different+=$relative; continue }
    if ((Get-FileHash -LiteralPath $source -Algorithm SHA256).Hash -ne (Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash) { $different+=$relative }
}
if ($different.Count) { throw ('安装文件与发布文件不一致：'+($different -join ', ')) }
if (Test-Path -LiteralPath (Join-Path $target 'data')) { throw '安装包包含用户 data 目录。' }
if (@(Get-ChildItem -LiteralPath $single -Force).Count -ne 1) { throw '安装器依赖或生成了旁置文件。' }

# Upgrade preserves settings and unknown user files while removing obsolete managed files.
$data=Join-Path $target 'data'
New-Item -ItemType Directory -Path $data -Force | Out-Null
Set-Content -LiteralPath (Join-Path $data '保留验证.txt') -Value 'preserve-data'
Set-Content -LiteralPath (Join-Path $target '用户文件.txt') -Value 'preserve-user-file'
Set-Content -LiteralPath (Join-Path $target 'obsolete-managed.txt') -Value 'old-managed-file'
Add-Content -LiteralPath (Join-Path $target 'wushiZIP-install-manifest.txt') -Value 'obsolete-managed.txt'
Run-Checked $setup $arguments
if ((Get-Content -LiteralPath (Join-Path $data '保留验证.txt') -Raw).Trim() -ne 'preserve-data') { throw '升级丢失 data。' }
if ((Get-Content -LiteralPath (Join-Path $target '用户文件.txt') -Raw).Trim() -ne 'preserve-user-file') { throw '升级丢失用户文件。' }
if (Test-Path -LiteralPath (Join-Path $target 'obsolete-managed.txt')) { throw '升级没有清理旧版清单中的文件。' }

$runReport=Join-Path $TestDirectory '已安装程序运行报告.json'
Run-Checked (Join-Path $target 'wushiZIP.exe') @('--right-click','--checksum-view',(Join-Path $target 'LICENSE.txt'),'--algorithm','CRC32','--report',$runReport)
$run=Get-Content -LiteralPath $runReport -Raw | ConvertFrom-Json
if (-not $run.Success -or $run.ManifestCreated) { throw '安装后程序校验码运行验证失败。' }
$result=[ordered]@{
    Success=$true
    SingleInstallerFile=$true
    InstallerBytes=(Get-Item -LiteralPath $setup).Length
    ComparedPayloadFiles=$files.Count
    PayloadMismatches=$different.Count
    UserDataExcluded=$true
    UpgradePreservesData=$true
    UpgradePreservesUnknownFiles=$true
    UpgradeRemovesStaleManagedFiles=$true
    InstalledProgramRan=$true
    SystemRegistrationSkipped=$true
    InstalledProgram=Join-Path $target 'wushiZIP.exe'
}
$result | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $TestDirectory '验收报告.json') -Encoding utf8
$result | ConvertTo-Json
