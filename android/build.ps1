# 无 Gradle 构建：aapt2 -> javac -> R8（混淆/优化/DEX）-> zipalign -> apksigner
$ErrorActionPreference = 'Stop'

# ---- 路径 ----
$PROJ = Split-Path -Parent $MyInvocation.MyCommand.Path
$ROOT = Split-Path -Parent $PROJ

$SDK = $env:AZP_SDK
if (-not $SDK) { $SDK = $env:ANDROID_HOME }
if (-not $SDK) { $SDK = $env:ANDROID_SDK_ROOT }
if (-not $SDK) { throw '找不到 Android SDK：请设置 AZP_SDK 或 ANDROID_HOME' }

$JDK = $env:AZP_JDK
if (-not $JDK) { $JDK = $env:JAVA_HOME }
if (-not $JDK) {
    $javacCmd = Get-Command javac.exe -ErrorAction SilentlyContinue
    if ($javacCmd) { $JDK = Split-Path -Parent (Split-Path -Parent $javacCmd.Source) }
}
if (-not $JDK) { throw '找不到 JDK：请设置 AZP_JDK 或 JAVA_HOME' }
$env:JAVA_HOME = $JDK

# 中间产物目录（默认 android/work，已在 .gitignore 中忽略）；路径含中文时可用 AZP_WORK 指定纯英文目录
$WORK = $env:AZP_WORK
if (-not $WORK) { $WORK = Join-Path $ROOT 'android\work' }

$BT       = Join-Path $SDK 'build-tools\35.0.0'
$PLATFORM = Join-Path $SDK 'platforms\android-34\android.jar'
$aapt2    = Join-Path $BT 'aapt2.exe'
$zipalign = Join-Path $BT 'zipalign.exe'
$apksigner= Join-Path $BT 'apksigner.bat'
$javac    = Join-Path $JDK 'bin\javac.exe'
$java     = Join-Path $JDK 'bin\java.exe'
$jar      = Join-Path $JDK 'bin\jar.exe'
$keytool  = Join-Path $JDK 'bin\keytool.exe'

# 构建依赖（由 tools/fetch-deps.ps1 下载；也可用 AZP_DEPS 指向别处）
$DEPS = $env:AZP_DEPS
if (-not $DEPS) { $DEPS = Join-Path $ROOT 'tools\deps' }
function Find-DependencyJar([string[]]$Candidates, [string]$Label, [bool]$Required = $true) {
    foreach ($candidate in $Candidates) {
        if ($candidate -and (Test-Path $candidate)) { return (Resolve-Path $candidate).Path }
    }
    if ($Required) { throw ('缺少依赖 ' + $Label + '。请先运行 tools\fetch-deps.ps1，或设置 AZP_DEPS。') }
    return $null
}
$SHIZUKU_API = Find-DependencyJar @(
    (Join-Path $DEPS 'api-13.1.5\classes.jar'),
    (Join-Path $DEPS 'api\classes.jar')
) 'Shizuku API'
$SHIZUKU_PROVIDER = Find-DependencyJar @(
    (Join-Path $DEPS 'provider-13.1.5\classes.jar'),
    (Join-Path $DEPS 'provider\classes.jar')
) 'Shizuku Provider'
$SHIZUKU_AIDL = Find-DependencyJar @(
    (Join-Path $DEPS 'aidl\classes.jar'),
    (Join-Path $DEPS 'aidl-13.1.5\classes.jar')
) 'Shizuku AIDL'
$ANNOTATION = Find-DependencyJar @(
    (Join-Path $DEPS 'annotation\classes.jar'),
    (Join-Path $DEPS 'annotation.jar')
) 'AndroidX Annotation' $false

# Google R8 固定版本（由 fetch-deps.ps1 下载；也可用 AZP_R8 指定）
$R8 = $env:AZP_R8
if (-not $R8) { $R8 = Join-Path $ROOT 'tools\r8\r8.jar' }
if (-not (Test-Path $R8)) { throw ('缺少 R8: ' + $R8 + '。请先运行 tools\fetch-deps.ps1，或设置 AZP_R8。') }
$R8 = (Resolve-Path $R8).Path
$R8_RULES = Join-Path $PROJ 'proguard-rules.pro'
if (-not (Test-Path $R8_RULES)) { throw ('缺少 R8 规则文件: ' + $R8_RULES) }

# ---- 签名：AZP_KS 未指定时使用本地 keystore/azp.jks，不存在则生成调试证书 ----
$KS = $env:AZP_KS
if (-not $KS) { $KS = Join-Path $ROOT 'keystore\azp.jks' }
$KS_PASS = $env:AZP_KS_PASS
if (-not $KS_PASS) { $KS_PASS = 'azpdebug' }
$KS_ALIAS = $env:AZP_KS_ALIAS
if (-not $KS_ALIAS) { $KS_ALIAS = 'azpdebug' }
if (-not (Test-Path $KS)) {
    if ($env:AZP_KS) { throw ('找不到 AZP_KS 指定的签名文件: ' + $KS) }
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $KS) | Out-Null
    & $keytool -genkeypair -keystore $KS -storepass $KS_PASS -keypass $KS_PASS -alias $KS_ALIAS -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=AzurToolbox Debug, O=AzurToolbox, C=CN' | Out-Null
    if ($LASTEXITCODE -ne 0 -or -not (Test-Path $KS)) { throw ('生成调试签名失败: ' + $KS) }
    Write-Host ('[签名] 已生成调试证书（仅供自测）: ' + $KS)
}

if (-not (Test-Path $aapt2))    { throw ('缺少 aapt2: ' + $aapt2) }
if (-not (Test-Path $PLATFORM)) { throw ('缺少 android.jar: ' + $PLATFORM) }
foreach ($dep in @($SHIZUKU_API, $SHIZUKU_PROVIDER, $SHIZUKU_AIDL)) {
    if (-not (Test-Path $dep)) { throw ('缺少构建依赖: ' + $dep + '（先运行 tools/fetch-deps.ps1，或设置 AZP_DEPS）') }
}

if (Test-Path $WORK) { Remove-Item $WORK -Recurse -Force }
New-Item -ItemType Directory -Force -Path $WORK | Out-Null
$SRC = Join-Path $WORK 'src'
New-Item -ItemType Directory -Force -Path $SRC, (Join-Path $PROJ 'out') | Out-Null

# 引擎源码以 src/main/java/azptool 为准
$ENGINE = Join-Path $ROOT 'src\main\java\azptool'
$ENGINE_DST = Join-Path $PROJ 'app\java\azptool'
New-Item -ItemType Directory -Force -Path $ENGINE_DST | Out-Null
Copy-Item (Join-Path $ENGINE '*.java') $ENGINE_DST -Force
Write-Host ('[0/6] 同步引擎源码: ' + (Get-ChildItem $ENGINE_DST -Filter *.java).Count + ' 个')

Copy-Item (Join-Path $PROJ 'app\*') $SRC -Recurse -Force

Write-Host '[1/6] aapt2'
$resZip = Join-Path $WORK 'res.zip'
& $aapt2 compile --dir (Join-Path $SRC 'res') -o $resZip
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile 失败' }
$genDir = Join-Path $WORK 'gen'
New-Item -ItemType Directory -Force -Path $genDir | Out-Null
$baseApk = Join-Path $WORK 'base.apk'
& $aapt2 link -o $baseApk -I $PLATFORM --manifest (Join-Path $SRC 'AndroidManifest.xml') -R $resZip -A (Join-Path $SRC 'assets') --java $genDir --auto-add-overlay --min-sdk-version 26 --target-sdk-version 28
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link 失败' }

Write-Host '[2/6] javac'
$classes = Join-Path $WORK 'classes'
New-Item -ItemType Directory -Force -Path $classes | Out-Null
$sources = Get-ChildItem -Path (Join-Path $SRC 'java'), $genDir -Recurse -Filter *.java | ForEach-Object { $_.FullName }
# 源文件多，命令行会超长 → 用 @argfile 传列表
$argFile = Join-Path $WORK 'sources.txt'
$sources | Set-Content -Path $argFile -Encoding ASCII
$compileClasspath = (@($PLATFORM, $SHIZUKU_PROVIDER, $SHIZUKU_API, $ANNOTATION, $SHIZUKU_AIDL) | Where-Object { $_ }) -join ';'
& $javac -encoding UTF-8 -nowarn -source 8 -target 8 -sourcepath $SRC -bootclasspath $PLATFORM -classpath $compileClasspath -d $classes "@$argFile"
if ($LASTEXITCODE -ne 0) { throw 'javac 失败' }

Write-Host '[3/6] R8 混淆、优化并生成 DEX'
$dexDir = Join-Path $WORK 'dex'
New-Item -ItemType Directory -Force -Path $dexDir | Out-Null
$classJar = Join-Path $WORK 'classes.jar'
& $jar cf $classJar -C $classes .
if ($LASTEXITCODE -ne 0) { throw '生成 classes.jar 失败' }
$mapping = Join-Path $WORK 'mapping.txt'
$r8Args = @(
    '-cp', $R8,
    'com.android.tools.r8.R8',
    '--release',
    '--min-api', '26',
    '--lib', $PLATFORM,
    '--pg-conf', $R8_RULES,
    '--pg-map-output', $mapping,
    '--output', $dexDir
)
if ($ANNOTATION) { $r8Args += @('--lib', $ANNOTATION) }
$r8Args += @($classJar, $SHIZUKU_API, $SHIZUKU_PROVIDER, $SHIZUKU_AIDL)
& $java @r8Args
if ($LASTEXITCODE -ne 0) { throw 'R8 混淆编译失败；请查看上方错误信息' }

Write-Host '[4/6] 打包全部 DEX'
$dexFiles = Get-ChildItem -Path $dexDir -Filter 'classes*.dex' -File | Sort-Object Name
if (-not $dexFiles -or $dexFiles.Count -eq 0) { throw 'R8 没有生成 DEX 文件' }
foreach ($dexFile in $dexFiles) {
    & $jar uf $baseApk -C $dexDir $dexFile.Name
    if ($LASTEXITCODE -ne 0) { throw ('打包 ' + $dexFile.Name + ' 失败') }
}

Write-Host '[5/6] zipalign'
$aligned = Join-Path $WORK 'aligned.apk'
& $zipalign -f -p 4 $baseApk $aligned
if ($LASTEXITCODE -ne 0) { throw 'zipalign 失败' }

Write-Host '[6/6] 签名'
$signed = Join-Path $WORK 'signed.apk'
& $apksigner sign --ks $KS --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" --ks-key-alias $KS_ALIAS --out $signed $aligned
if ($LASTEXITCODE -ne 0) { throw 'apksigner 失败' }

$APP_NAME = '蓝色星原安卓工具'
$MANIFEST = Join-Path $PROJ 'app\AndroidManifest.xml'
$verMatch = [regex]::Match((Get-Content -LiteralPath $MANIFEST -Raw -Encoding UTF8), 'android:versionName="([^"]+)"')
if (-not $verMatch.Success) { throw ('读不到 versionName: ' + $MANIFEST) }
$VERSION_NAME = $verMatch.Groups[1].Value
$final = Join-Path (Join-Path $PROJ 'out') ($APP_NAME + '-' + $VERSION_NAME + '.apk')
Copy-Item $signed $final -Force
Copy-Item $mapping (Join-Path $PROJ 'out\mapping.txt') -Force
Write-Host ('APK: ' + $final + '  ' + [math]::Round((Get-Item $final).Length / 1MB, 2) + ' MB')
Write-Host ('R8 mapping: ' + (Join-Path $PROJ 'out\mapping.txt') + '（请勿随 APK 发布）')
