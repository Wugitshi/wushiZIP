param([string]$Executable = '', [string]$Label = '正式版')
$ErrorActionPreference = 'Stop'
$workspaceRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$validationRoot = Join-Path $workspaceRoot '缓存\验证'
$packageRoot = Join-Path $workspaceRoot 'PC'
if (!$Executable) { $Executable = Join-Path $packageRoot 'wushiZIP.exe' }
$inputFile = 'D:\下载\qq\5.3.3凸透镜成像题-调整高度【AZ】\5.3.3凸透镜成像题-调整高度【AZ】.mp4'
$report = Join-Path $validationRoot ($Label + '.json')
$sourceHash = (Get-FileHash -LiteralPath $inputFile -Algorithm SHA256).Hash
$dataHashes = @(Get-ChildItem -LiteralPath (Join-Path $packageRoot 'data') -File | Sort-Object Name | ForEach-Object { $_.Name + ':' + (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash })
$startInfo = [Diagnostics.ProcessStartInfo]::new($Executable)
$startInfo.UseShellExecute = $false
$startInfo.CreateNoWindow = $true
foreach ($argument in @('--extract', $inputFile, '--output', (Join-Path $validationRoot $Label), '--report', $report, '--password-book', '--no-save-passwords', '--data-dir', (Join-Path $packageRoot 'data'))) {
    $startInfo.ArgumentList.Add($argument)
}
$watch = [Diagnostics.Stopwatch]::StartNew()
$process = [Diagnostics.Process]::Start($startInfo)
Write-Output ($Label + '进程 ID：' + $process.Id)
while (!$process.WaitForExit(1000)) {
    if ($watch.Elapsed.TotalSeconds -ge 180) {
        $process.Kill($true)
        $process.WaitForExit()
        throw '验证超过 180 秒，已停止本次验证进程。'
    }
}
$watch.Stop()
$sourceUnchanged = $sourceHash -ceq (Get-FileHash -LiteralPath $inputFile -Algorithm SHA256).Hash
$afterDataHashes = @(Get-ChildItem -LiteralPath (Join-Path $packageRoot 'data') -File | Sort-Object Name | ForEach-Object { $_.Name + ':' + (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash })
$dataUnchanged = ($dataHashes -join "`n") -ceq ($afterDataHashes -join "`n")
$result = Get-Content -LiteralPath $report -Raw | ConvertFrom-Json
[ordered]@{ Seconds = $watch.Elapsed.TotalSeconds; ExitCode = $process.ExitCode; SourceUnchanged = $sourceUnchanged; DataUnchanged = $dataUnchanged; Result = $result.Result; LogCount = $result.Log.Count } | ConvertTo-Json -Depth 5
[ordered]@{ Seconds = $watch.Elapsed.TotalSeconds; ExitCode = $process.ExitCode; SourceUnchanged = $sourceUnchanged; DataUnchanged = $dataUnchanged } | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $validationRoot ($Label + '-耗时.json')) -Encoding utf8
if ($process.ExitCode -ne 0) { throw ('验证失败，请查看 ' + $report) }
if (!$sourceUnchanged -or !$dataUnchanged) { throw '验证期间原文件或用户数据发生变化。' }
