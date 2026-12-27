# 编译并运行识别框架 / 体力计算的自检（纯 Java，不需要 Android SDK，只要有 JDK）。
# 用法：在仓库根目录执行  powershell -File tools\selftest\run.ps1
$ErrorActionPreference = 'Stop'
$root = Resolve-Path (Join-Path $PSScriptRoot '..\..')
$j = Join-Path $root 'android\app\java\com\azp\defog'
$out = Join-Path ([System.IO.Path]::GetTempPath()) ('azp-selftest-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $out | Out-Null
# 沙箱 / 受控文件夹一类的环境里 javac 在 Temp 下建不了包目录（报 could not create parent directories），
# 先用一个空类探一下，不行就退到工程目录
$probe = Join-Path $out 'Probe.java'
Set-Content -Path $probe -Value 'public class Probe {}' -Encoding ASCII
& javac -d $out $probe 2>$null
if ($LASTEXITCODE -ne 0 -or -not (Test-Path (Join-Path $out 'Probe.class'))) {
    $out = Join-Path $root '.selftest-out'
    if (Test-Path $out) { Remove-Item $out -Recurse -Force }
    New-Item -ItemType Directory -Path $out | Out-Null
    Write-Host ('Temp 目录不能用于编译，输出改到 ' + $out)
}
$src = @()
$src += (Get-ChildItem (Join-Path $j 'vision') -Filter *.java).FullName
$src += (Get-ChildItem (Join-Path $j 'mapnav') -Filter *.java).FullName
foreach ($n in 'Stamina','StaminaState','StaminaMath','StaminaValidator','StaminaTracker','StaminaTask','StaminaFlow','StripReader','ProcProbe','CloseWatch') {
    $src += (Join-Path $j "stamina\$n.java")
}
$src += (Join-Path $j 'overlay\HudGeometry.java')
$src += (Join-Path $j 'overlay\HudData.java')
$src += (Join-Path $root 'tools\selftest\SelfTest.java')
$src += (Join-Path $root 'tools\selftest\SceneTests.java')
$src += (Join-Path $root 'tools\selftest\HudTests.java')
$src += (Join-Path $root 'tools\selftest\MapnavTests.java')
$src += (Join-Path $root 'tools\selftest\FogTests.java')
$src += (Join-Path $root 'tools\selftest\CloseTests.java')
$src += (Join-Path $root 'tools\selftest\MapPackTests.java')
$src += (Join-Path $root 'tools\selftest\BigMapTests.java')
$src += (Join-Path $root 'tools\selftest\ImportTests.java')
$src += (Join-Path $root 'tools\selftest\MapUxTests.java')
$src += (Join-Path $root 'tools\selftest\FlightTests.java')
& javac -encoding UTF-8 -source 8 -target 8 -nowarn -d $out @src
if ($LASTEXITCODE -ne 0) { throw 'javac 失败' }
& java '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' -cp $out SelfTest
exit $LASTEXITCODE
