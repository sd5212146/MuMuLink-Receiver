# Builds MuMuLink-Receiver.apk without Gradle:
#   aapt2 compile/link -> javac -> jar -> d8 -> zip classes.dex -> zipalign -> apksigner
# Pure ASCII script (PS 5.1 safe). Run:  powershell -ExecutionPolicy Bypass -File build_apk.ps1
param(
    [string]$OutApk = '',
    [switch]$Clean
)
$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$proj = Join-Path $root 'MuMuReceiver'

# Version: standalone repo keeps it in version.txt; when mirrored inside the MuMuLink
# workspace the PC app csproj stays the single source of truth.
$verName = ''
$verFile = Join-Path $root 'version.txt'
if (Test-Path $verFile) { $verName = (Get-Content -Raw $verFile).Trim() }
if ([string]::IsNullOrEmpty($verName)) {
    $pcCsproj = Join-Path $root '..\..\src\MuMuLink.App\MuMuLink.App.csproj'
    if (-not (Test-Path $pcCsproj)) { throw "no version: create version.txt or keep the PC csproj at $pcCsproj" }
    $verText = Get-Content -Raw -Encoding UTF8 $pcCsproj
    $verMatch = [regex]::Match($verText, '<Version>\s*([0-9]+\.[0-9]+\.[0-9]+)\s*</Version>')
    if (-not $verMatch.Success) { throw 'cannot read <Version> from PC csproj' }
    $verName = $verMatch.Groups[1].Value
}
$verParts = $verName.Split('.')
$verCode = [int]$verParts[0] * 10000 + [int]$verParts[1] * 100 + [int]$verParts[2]
Write-Host ("version {0} (code {1})" -f $verName, $verCode)
$sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$bt = Join-Path $sdk 'build-tools\36.0.0'
$androidJar = Join-Path $sdk 'platforms\android-36\android.jar'
$jdk = 'C:\JDK21'
$java = Join-Path $jdk 'bin\java.exe'
$javac = Join-Path $jdk 'bin\javac.exe'
$jar = Join-Path $jdk 'bin\jar.exe'
$keytool = Join-Path $jdk 'bin\keytool.exe'

$build = Join-Path $proj 'build'
$obj = Join-Path $build 'obj'
$dexDir = Join-Path $build 'dex'
$genDir = Join-Path $build 'gen'

if (-not (Test-Path $androidJar)) { throw "android.jar not found: $androidJar" }
if (-not (Test-Path (Join-Path $bt 'aapt2.exe'))) { throw "aapt2 not found under $bt" }
if (-not (Test-Path $java)) { throw "java not found: $java" }

if ($Clean -and (Test-Path $build)) { Remove-Item -Recurse -Force $build }
New-Item -ItemType Directory -Force -Path $obj, $dexDir, $genDir | Out-Null

Write-Host '[1/7] aapt2 compile resources...'
$resZip = Join-Path $build 'res.zip'
& (Join-Path $bt 'aapt2.exe') compile --dir (Join-Path $proj 'res') -o $resZip
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }

Write-Host '[2/7] aapt2 link manifest...'
$baseApk = Join-Path $build 'base.apk'
$assetsDir = Join-Path $proj 'assets'
if (-not (Test-Path (Join-Path $assetsDir 'scrcpy-server'))) { throw 'assets\scrcpy-server missing (needed for direct ADB mode)' }
& (Join-Path $bt 'aapt2.exe') link -o $baseApk -I $androidJar --manifest (Join-Path $proj 'AndroidManifest.xml') -R $resZip -A $assetsDir --java $genDir --min-sdk-version 24 --target-sdk-version 34 --version-code $verCode --version-name $verName --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

Write-Host '[3/7] javac...'
$srcFiles = Get-ChildItem -Recurse -Path (Join-Path $proj 'src'), $genDir -Filter *.java | ForEach-Object { $_.FullName }
$argFile = Join-Path $build 'sources.txt'
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllLines($argFile, $srcFiles, $utf8NoBom)
$clsJar = Join-Path $build 'classes.jar'
$lambdaStubs = Join-Path $bt 'core-lambda-stubs.jar'
$cp = $androidJar + ';' + $lambdaStubs
$ErrorActionPreference = 'Continue'
& $javac -encoding UTF-8 -source 8 -target 8 -nowarn -bootclasspath $androidJar -classpath $cp -d $obj "@$argFile" 2>&1 | ForEach-Object { Write-Host $_ }
$javacCode = $LASTEXITCODE
$ErrorActionPreference = 'Stop'
if ($javacCode -ne 0) { throw 'javac failed' }
& $jar cf $clsJar -C $obj .
if ($LASTEXITCODE -ne 0) { throw 'jar failed' }

Write-Host '[4/7] d8 dex...'
& $java -cp (Join-Path $bt 'lib\d8.jar') com.android.tools.r8.D8 --release --min-api 24 --lib $androidJar --output $dexDir $clsJar
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }
$dexFile = Join-Path $dexDir 'classes.dex'
if (-not (Test-Path $dexFile)) { throw 'classes.dex not produced' }

Write-Host '[5/7] add classes.dex into apk...'
Add-Type -AssemblyName System.IO.Compression.FileSystem
Add-Type -AssemblyName System.IO.Compression
$zip = [System.IO.Compression.ZipFile]::Open($baseApk, [System.IO.Compression.ZipArchiveMode]::Update)
$entry = $zip.GetEntry('classes.dex')
if ($entry) { $entry.Delete() }
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $dexFile, 'classes.dex', [System.IO.Compression.CompressionLevel]::NoCompression) | Out-Null
$zip.Dispose()

Write-Host '[6/7] zipalign...'
$aligned = Join-Path $build 'aligned.apk'
if (Test-Path $aligned) { Remove-Item -Force $aligned }
& (Join-Path $bt 'zipalign.exe') -f -p 4 $baseApk $aligned
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed' }

Write-Host '[7/7] sign...'
$ks = Join-Path $root 'mumulink.keystore'
if (-not (Test-Path $ks)) {
    $ErrorActionPreference = 'Continue'
    & $keytool -genkeypair -keystore $ks -storepass mumulink123 -keypass mumulink123 -alias mumulink -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=MuMuLink, OU=MuMuLink, O=MuMuLink, L=CN, C=CN' 2>&1 | Out-Null
    $ErrorActionPreference = 'Stop'
    if (-not (Test-Path $ks)) { throw 'keystore generation failed' }
}
if ([string]::IsNullOrEmpty($OutApk)) { $OutApk = Join-Path $root 'MuMuLink-Receiver.apk' }
if (Test-Path $OutApk) { Remove-Item -Force $OutApk }
$ErrorActionPreference = 'Continue'
& $java -jar (Join-Path $bt 'lib\apksigner.jar') sign --ks $ks --ks-key-alias mumulink --ks-pass pass:mumulink123 --key-pass pass:mumulink123 --min-sdk-version 24 --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --out $OutApk $aligned 2>&1 | Out-Null
$signCode = $LASTEXITCODE
$ErrorActionPreference = 'Stop'
if ($signCode -ne 0) { throw 'apksigner failed' }

& $java -jar (Join-Path $bt 'lib\apksigner.jar') verify --print-certs $OutApk 2>&1 | ForEach-Object { Write-Host $_ }
$size = (Get-Item $OutApk).Length
Write-Host ("APK OK: {0} ({1:N0} bytes)" -f $OutApk, $size)
exit 0
