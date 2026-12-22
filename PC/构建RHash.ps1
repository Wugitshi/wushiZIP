param([string]$Compiler = "gcc")
$ErrorActionPreference = 'Stop'
$source = Join-Path $PSScriptRoot 'third_party\RHash\librhash'
$workspace = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$outputDir = Join-Path $workspace 'PC\tools\checksum'
$output = Join-Path $outputDir 'librhash.dll'
if (-not (Test-Path (Join-Path $source 'rhash.h'))) { throw "LibRHash source not found: $source" }
if (-not (Get-Command $Compiler -ErrorAction SilentlyContinue)) { throw "A MinGW-w64 GCC compiler is required: $Compiler" }
New-Item -ItemType Directory -Path $outputDir -Force | Out-Null
$cFiles = Get-ChildItem -LiteralPath $source -Filter '*.c' | Where-Object { $_.Name -notin @('test_lib.c', 'test_utils.c') } | ForEach-Object { $_.FullName }
& $Compiler -shared -O2 -std=c99 -DRHASH_EXPORTS -DRHASH_XVERSION=0x010407 -I $source -o $output @cFiles -lws2_32
if ($LASTEXITCODE -ne 0) { throw "LibRHash build failed with exit code $LASTEXITCODE" }
Write-Output "Built $output"
