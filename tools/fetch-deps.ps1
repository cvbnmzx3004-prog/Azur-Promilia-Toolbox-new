# 下载并解包构建所需的 Shizuku AAR、AndroidX Annotation 与 Google R8
# 产物放在 tools/deps/ 与 tools/r8/ 下，android/build.ps1 会从这里取依赖
$ErrorActionPreference = 'Stop'

$deps = Join-Path $PSScriptRoot 'deps'
New-Item -ItemType Directory -Force -Path $deps | Out-Null
Add-Type -AssemblyName System.IO.Compression.FileSystem

$items = @(
    @{ name = 'api-13.1.5';      url = 'https://repo1.maven.org/maven2/dev/rikka/shizuku/api/13.1.5/api-13.1.5.aar' },
    @{ name = 'provider-13.1.5'; url = 'https://repo1.maven.org/maven2/dev/rikka/shizuku/provider/13.1.5/provider-13.1.5.aar' },
    @{ name = 'aidl';            url = 'https://repo1.maven.org/maven2/dev/rikka/shizuku/aidl/13.1.5/aidl-13.1.5.aar' }
)

foreach ($it in $items) {
    $dir = Join-Path $deps $it.name
    $jar = Join-Path $dir 'classes.jar'
    if (Test-Path $jar) { Write-Host ('skip ' + $it.name); continue }
    Write-Host ('download ' + $it.name)
    $aar = Join-Path $deps ($it.name + '.aar')
    & curl.exe -fSL --retry 3 -o $aar $it.url
    if ($LASTEXITCODE -ne 0 -or -not (Test-Path $aar)) { throw ('下载失败: ' + $it.name) }
    if (Test-Path $dir) { Remove-Item $dir -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    [IO.Compression.ZipFile]::ExtractToDirectory($aar, $dir)
    if (-not (Test-Path $jar)) { throw ('解包失败: ' + $it.name) }
}

# AndroidX Annotation（仅作为编译 / R8 库依赖，不打入 APK）。
$annVersion = '1.3.0'
$annArtifact = 'annotation'
$annStampValue = $annArtifact + '-' + $annVersion
$annDir = Join-Path $deps 'annotation'
$annJar = Join-Path $annDir 'classes.jar'
$annStamp = Join-Path $annDir 'version.txt'
$needAnn = $true
if (Test-Path $annJar) {
    if ((Test-Path $annStamp) -and ((Get-Content -LiteralPath $annStamp -Raw).Trim() -eq $annStampValue) -and (Get-Item $annJar).Length -gt 25000) { $needAnn = $false }
}
if ($needAnn) {
    Write-Host ('download AndroidX Annotation ' + $annVersion + ' (' + $annArtifact + ')')
    New-Item -ItemType Directory -Force -Path $annDir | Out-Null
    $annUrl = 'https://dl.google.com/dl/android/maven2/androidx/annotation/annotation/' + $annVersion + '/annotation-' + $annVersion + '.jar'
    & curl.exe -fSL --retry 3 -o $annJar $annUrl
    if ($LASTEXITCODE -ne 0 -or -not (Test-Path $annJar) -or (Get-Item $annJar).Length -lt 25000) { throw ('AndroidX Annotation 下载失败：' + $annUrl) }
    Set-Content -LiteralPath $annStamp -Value $annStampValue -Encoding ASCII
} else { Write-Host ('skip AndroidX Annotation ' + $annVersion) }

# Google R8（固定版本，避免不同电脑构建结果变化）。
$r8Version = '9.5.26'
$r8Dir = Join-Path $PSScriptRoot 'r8'
$r8Jar = Join-Path $r8Dir 'r8.jar'
New-Item -ItemType Directory -Force -Path $r8Dir | Out-Null
if (-not (Test-Path $r8Jar) -or (Get-Item $r8Jar).Length -lt 1000000) {
    $r8Url = 'https://storage.googleapis.com/r8-releases/raw/' + $r8Version + '/r8.jar'
    $tmp = $r8Jar + '.download'
    if (Test-Path $tmp) { Remove-Item $tmp -Force }
    Write-Host ('download R8 ' + $r8Version)
    & curl.exe -fSL --retry 3 -o $tmp $r8Url
    if ($LASTEXITCODE -ne 0 -or -not (Test-Path $tmp) -or (Get-Item $tmp).Length -lt 1000000) {
        if (Test-Path $tmp) { Remove-Item $tmp -Force }
        throw ('R8 下载失败：' + $r8Url)
    }
    Move-Item -LiteralPath $tmp -Destination $r8Jar -Force
} else { Write-Host ('skip R8 ' + $r8Version) }

Write-Host ('依赖就绪: ' + $deps)
Write-Host ('R8 就绪: ' + $r8Jar)
