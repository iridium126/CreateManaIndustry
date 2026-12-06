# Compatibility entry point: use the normal Gradle classpath, not generated launcher files.
param([string]$YsmJar = 'run/mods/ysm-2.6.5-neoforge+mc1.21.1-release.jar')
$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$fixture = if ([IO.Path]::IsPathRooted($YsmJar)) { $YsmJar } else { Join-Path $repo $YsmJar }
if (-not (Test-Path -LiteralPath $fixture -PathType Leaf)) { throw "Supported YSM fixture not found: $fixture" }
Push-Location $repo
try {
    & .\gradlew.bat -I scripts/ysm/compiled-validation.init.gradle "-Dcmi.ysm.jar=$fixture" validateYsmGeometry validateYsmRuntimeSymbols --offline
    if ($LASTEXITCODE -ne 0) { throw 'YSM geometry or symbol validation failed' }
} finally { Pop-Location }
