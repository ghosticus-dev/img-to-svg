# Windows x64. Installs only into this project's .tools directory.
# Review the Android SDK license prompts before accepting them.
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$root = Split-Path -Parent $PSScriptRoot
$tools = Join-Path $root '.tools'
$downloads = Join-Path $tools 'downloads'
$sdk = Join-Path $tools 'android-sdk'
$jdkVersion = '17.0.21.1-1'
$gradleHash = '20f1b1176237254a6fc204d8434196fa11a4cfb387567519c61556e8710aed78'
$wrapperHash = '81a82aaea5abcc8ff68b3dfcb58b3c3c429378efd98e7433460610fecd7ae45f'
$sdkHash = '90ae805d20434428bffcb699c290860f19bb5f66a67e6b330067e3de801fb04a'

function Fetch-Verified([string]$url, [string]$path, [string]$sha256) {
    if (-not (Test-Path -LiteralPath $path)) {
        Write-Host "Downloading $url"
        Invoke-WebRequest -Uri $url -OutFile "$path.partial"
        if ((Get-FileHash -Algorithm SHA256 -LiteralPath "$path.partial").Hash -ne $sha256) {
            throw "SHA-256 mismatch for $url. No archive was installed."
        }
        Move-Item -LiteralPath "$path.partial" -Destination $path
    }
    if ((Get-FileHash -Algorithm SHA256 -LiteralPath $path).Hash -ne $sha256) {
        throw "Cached archive failed SHA-256 verification: $path"
    }
}

function Assert-Success([string]$step) {
    if ($LASTEXITCODE -ne 0) { throw "$step failed with exit code $LASTEXITCODE." }
}

if ($env:PROCESSOR_ARCHITECTURE -ne 'AMD64') { throw 'This bootstrap supports Windows x64 only.' }
foreach ($hostName in @('aka.ms', 'dl.google.com', 'services.gradle.org', 'repo.maven.apache.org')) {
    try { [void][System.Net.Dns]::GetHostAddresses($hostName) }
    catch { throw "Unable to resolve $hostName. Run from a network-enabled terminal before trying again." }
}
New-Item -ItemType Directory -Force -Path $downloads, $sdk | Out-Null

# The JDK checksum is retrieved from Microsoft's official, version-specific checksum endpoint.
$jdkFile = "microsoft-jdk-$jdkVersion-windows-x64.zip"
$jdkUrl = "https://aka.ms/download-jdk/$jdkFile"
$checksumPath = Join-Path $downloads "$jdkFile.sha256sum.txt"
if (-not (Test-Path -LiteralPath $checksumPath)) {
    Invoke-WebRequest -Uri "$jdkUrl.sha256sum.txt" -OutFile $checksumPath
}
$match = [regex]::Match((Get-Content -Raw -LiteralPath $checksumPath), '[a-fA-F0-9]{64}')
if (-not $match.Success) { throw 'Microsoft JDK checksum file is invalid.' }
$jdkZip = Join-Path $downloads $jdkFile
Fetch-Verified $jdkUrl $jdkZip $match.Value
$jdkRoot = Join-Path $tools 'jdk'
if (-not (Test-Path -LiteralPath $jdkRoot)) { Expand-Archive -LiteralPath $jdkZip -DestinationPath $jdkRoot }
$jdk = Get-ChildItem -LiteralPath $jdkRoot -Directory | Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'bin\javac.exe') } | Select-Object -First 1
if (-not $jdk) { throw 'Could not locate extracted JDK. Inspect the .tools/jdk directory.' }
$env:JAVA_HOME = $jdk.FullName
$env:ANDROID_HOME = $sdk
$env:ANDROID_SDK_ROOT = $sdk
$env:ANDROID_USER_HOME = Join-Path $tools 'android-user'
$env:GRADLE_USER_HOME = Join-Path $tools 'gradle-home'
$env:Path = "$env:JAVA_HOME\bin;$sdk\platform-tools;$env:Path"
& "$env:JAVA_HOME\bin\java.exe" -version
Assert-Success 'JDK check'

$sdkZip = Join-Path $downloads 'commandlinetools-win-15859902_latest.zip'
Fetch-Verified 'https://dl.google.com/android/repository/commandlinetools-win-15859902_latest.zip' $sdkZip $sdkHash
$latest = Join-Path $sdk 'cmdline-tools\latest'
$sdkManager = Join-Path $latest 'bin\sdkmanager.bat'
if (-not (Test-Path -LiteralPath $sdkManager)) {
    $extract = Join-Path $tools 'sdk-extract'
    Expand-Archive -LiteralPath $sdkZip -DestinationPath $extract -Force
    New-Item -ItemType Directory -Force -Path $latest | Out-Null
    Copy-Item -Path (Join-Path $extract 'cmdline-tools\*') -Destination $latest -Recurse -Force
}
& $sdkManager "--sdk_root=$sdk" --licenses
Assert-Success 'SDK license review'
& $sdkManager "--sdk_root=$sdk" 'platform-tools' 'platforms;android-36' 'build-tools;35.0.0'
Assert-Success 'SDK package installation'

$gradleZip = Join-Path $downloads 'gradle-8.13-bin.zip'
Fetch-Verified 'https://services.gradle.org/distributions/gradle-8.13-bin.zip' $gradleZip $gradleHash
$gradle = Join-Path $tools 'gradle-8.13\bin\gradle.bat'
if (-not (Test-Path -LiteralPath $gradle)) { Expand-Archive -LiteralPath $gradleZip -DestinationPath $tools }

# Use an isolated minimal Gradle project to generate official wrapper launchers and JAR.
# This keeps wrapper generation independent of Android plugin resolution.
$wrapperProject = Join-Path $tools 'wrapper-bootstrap'
New-Item -ItemType Directory -Force -Path $wrapperProject | Out-Null
Set-Content -LiteralPath (Join-Path $wrapperProject 'settings.gradle') -Value "rootProject.name = 'wrapper-bootstrap'" -Encoding ascii
& $gradle -p $wrapperProject --no-daemon wrapper --gradle-version 8.13 --distribution-type bin --gradle-distribution-sha256-sum $gradleHash
Assert-Success 'Gradle wrapper generation'
$generatedJar = Join-Path $wrapperProject 'gradle\wrapper\gradle-wrapper.jar'
if ((Get-FileHash -Algorithm SHA256 -LiteralPath $generatedJar).Hash -ne $wrapperHash) { throw 'Generated wrapper JAR does not match the official checksum.' }
foreach ($file in @('gradlew', 'gradlew.bat', 'gradle\wrapper\gradle-wrapper.jar', 'gradle\wrapper\gradle-wrapper.properties')) {
    Copy-Item -LiteralPath (Join-Path $wrapperProject $file) -Destination (Join-Path $root $file) -Force
}

# The local SDK location is machine-specific and intentionally ignored by Git.
Set-Content -LiteralPath (Join-Path $root 'local.properties') -Value ('sdk.dir=' + $sdk.Replace('\','/').Replace(':','\:')) -Encoding ascii
Write-Host 'Bootstrap complete. Run .\scripts\build.ps1 from the project directory.'
