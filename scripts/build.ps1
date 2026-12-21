$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$tools = Join-Path $root '.tools'
$jdkRoot = Join-Path $tools 'jdk'
$sdk = Join-Path $tools 'android-sdk'
$wrapper = Join-Path $root 'gradlew.bat'
if (-not (Test-Path -LiteralPath $jdkRoot) -or -not (Test-Path -LiteralPath $wrapper)) {
    throw 'Run .\scripts\bootstrap.ps1 first from a network-enabled terminal.'
}
$jdk = Get-ChildItem -LiteralPath $jdkRoot -Directory | Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'bin\javac.exe') } | Select-Object -First 1
if (-not $jdk -or -not (Test-Path -LiteralPath (Join-Path $sdk 'platforms\android-36\android.jar'))) { throw 'Local JDK or API 36 SDK is missing. Run bootstrap.ps1.' }
$env:JAVA_HOME = $jdk.FullName
$env:ANDROID_HOME = $sdk
$env:ANDROID_SDK_ROOT = $sdk
$env:ANDROID_USER_HOME = Join-Path $tools 'android-user'
$env:GRADLE_USER_HOME = Join-Path $tools 'gradle-home'
$env:Path = "$env:JAVA_HOME\bin;$sdk\platform-tools;$env:Path"
# Recreate the generated SDK path after relocation, retaining any other properties.
$localProperties = Join-Path $root 'local.properties'
$sdkProperty = 'sdk.dir=' + $sdk.Replace('\','/').Replace(':','\:')
$otherProperties = @()
if (Test-Path -LiteralPath $localProperties) {
    $otherProperties = @(Get-Content -LiteralPath $localProperties | Where-Object { $_ -notmatch '^\s*sdk\.dir\s*[:=]' })
}
$desiredProperties = @($sdkProperty) + $otherProperties
if (-not (Test-Path -LiteralPath $localProperties) -or ((Get-Content -Raw -LiteralPath $localProperties).TrimEnd() -ne ($desiredProperties -join [Environment]::NewLine).TrimEnd())) {
    Set-Content -LiteralPath $localProperties -Value $desiredProperties -Encoding ascii
}
Push-Location -LiteralPath $root
try {
    & $wrapper :core:test :desktop:test :desktop:portableZip :app:assembleDebug :app:lintDebug
    if ($LASTEXITCODE -ne 0) { throw "Build or verification failed ($LASTEXITCODE)." }
} finally { Pop-Location }
