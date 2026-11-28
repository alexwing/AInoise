# Builds the release APK signed with the local release key and installs it over USB (adb).
# Installing over USB skips the "unknown app" flow that opening the APK from the file manager triggers.
#
#   .\tools\install-device.ps1 -Serial <device-serial>
#   .\tools\install-device.ps1 -NoInstall          # only build and show the signing certificate
#
# The keystore and its password stay outside the repository (default: ~/.android-keys/ainoise).
# The password is read from the file into environment variables for this process only; it is never printed.
param(
    [string]$Serial,
    [string]$KeyDir = (Join-Path $HOME '.android-keys\ainoise'),
    [string]$JavaHome = 'C:\Tools\jdk-21',
    [switch]$NoInstall
)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$keystore = Join-Path $KeyDir 'ainoise-release.jks'
$passwordFile = Join-Path $KeyDir 'release-passwords.txt'
if (-not (Test-Path $keystore)) { throw "Keystore not found: $keystore" }

$password = $env:ANDROID_KEYSTORE_PASSWORD
if (-not $password) {
    if (-not (Test-Path $passwordFile)) { throw "Set ANDROID_KEYSTORE_PASSWORD or keep $passwordFile" }
    $line = Get-Content $passwordFile | Where-Object { $_ -match '^Contrasena[^:]*:\s*(\S+)\s*$' } | Select-Object -First 1
    if (-not $line) { throw "No password line found in $passwordFile" }
    $password = ($line -replace '^Contrasena[^:]*:\s*', '').Trim()
}

if (Test-Path $JavaHome) { $env:JAVA_HOME = $JavaHome }
$env:ANDROID_KEYSTORE_FILE = $keystore
$env:ANDROID_KEYSTORE_PASSWORD = $password
$env:ANDROID_KEY_PASSWORD = $password
$env:ANDROID_KEY_ALIAS = 'ainoise'
try {
    Push-Location $root
    & .\gradlew.bat :app:assembleRelease --console=plain -q
    if ($LASTEXITCODE -ne 0) { throw 'Build failed' }
} finally {
    Pop-Location
    Remove-Item Env:ANDROID_KEYSTORE_PASSWORD, Env:ANDROID_KEY_PASSWORD, Env:ANDROID_KEYSTORE_FILE, Env:ANDROID_KEY_ALIAS -ErrorAction SilentlyContinue
}

$apk = Join-Path $root 'app\build\outputs\apk\release\app-release.apk'
$buildTools = Get-ChildItem (Join-Path $env:LOCALAPPDATA 'Android\Sdk\build-tools') | Sort-Object Name | Select-Object -Last 1
& (Join-Path $buildTools.FullName 'apksigner.bat') verify --print-certs $apk | Select-String 'certificate DN'

if ($NoInstall) { return }
$adbArgs = @()
if ($Serial) { $adbArgs += '-s', $Serial }
Write-Host 'Installing: accept the prompt on the phone.'
& adb @adbArgs install -r $apk
