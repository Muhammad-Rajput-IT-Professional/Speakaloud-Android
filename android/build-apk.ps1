param([switch]$SkipChecks)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
Push-Location $PSScriptRoot
try {
    $jdk = Get-ChildItem 'C:\Program Files\Microsoft\jdk-21*', 'C:\Program Files\Eclipse Adoptium\jdk-21*' -Directory -ErrorAction SilentlyContinue |
        Select-Object -First 1
    if ($jdk) { $env:JAVA_HOME = $jdk.FullName }
    if (!$env:JAVA_HOME -or !(Test-Path "$env:JAVA_HOME\bin\java.exe")) {
        throw 'Install JDK 21 first: winget install Microsoft.OpenJDK.21'
    }
    if (!$env:ANDROID_HOME) { $env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
    $testJdk = Join-Path $env:LOCALAPPDATA 'Speakaloud\android-tools\test-jdk'
    if (!$env:SPEAKALOUD_TEST_JAVA_HOME -and (Test-Path "$testJdk\bin\java.exe")) {
        $env:SPEAKALOUD_TEST_JAVA_HOME = $testJdk
    }
    if (!(Test-Path "$env:ANDROID_HOME\platforms\android-35\android.jar")) {
        throw 'Install Android SDK Platform 35 and Build Tools 35.0.0 using Android Studio SDK Manager.'
    }
    $runtimes = @(
        @{
            Name = 'sherpa-onnx-2.0.3.aar'
            Url = 'https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.3/sherpa-onnx-2.0.3.aar'
            Hash = '4C766E2E74C9D33D595338C21FE3B305C73BA45D47E96A235675C33142A2EC50'
        },
        @{
            Name = 'piper-phonemize-1.6.1.aar'
            Url = 'https://github.com/csukuangfj/piper-phonemize/releases/download/v1.6.1/piper-phonemize-1.6.1.aar'
            Hash = 'E8CF1B31C85A199F3258144BC5C4C23B1CE942C3E5ED7FEA7DD0D4227980E285'
        },
        @{
            Name = 'english-mfa-v3.0.0.tar.bz2'
            Directory = 'app\src\main\assets'
            Url = 'https://github.com/k2-fsa/sherpa-onnx/releases/download/fa-models/english-mfa-v3.0.0.tar.bz2'
            Hash = '5C9B19A3011306F58838186EAE97FDB73B7AF562C1A83DAE403BFFE9AA789A99'
        }
    )
    foreach ($runtime in $runtimes) {
        $directory = if ($runtime.Directory) { $runtime.Directory } else { 'app\libs' }
        $aar = Join-Path $PSScriptRoot "$directory\$($runtime.Name)"
        if (!(Test-Path $aar)) {
            New-Item -ItemType Directory -Force (Split-Path $aar) | Out-Null
            Invoke-WebRequest $runtime.Url -OutFile "$aar.part"
            if ((Get-FileHash "$aar.part" -Algorithm SHA256).Hash -ne $runtime.Hash) {
                Remove-Item -LiteralPath "$aar.part"
                throw "Download checksum mismatch: $($runtime.Name)"
            }
            Move-Item "$aar.part" $aar
        }
        if ((Get-FileHash $aar -Algorithm SHA256).Hash -ne $runtime.Hash) {
            throw "Speech component checksum mismatch. Remove $aar and retry."
        }
    }
    $tasks = @('assembleDebug')
    if (!$SkipChecks) { $tasks += @('testDebugUnitTest', 'lintDebug') }
    $tasks += 'exportDebugApk'
    if ($env:SPEAKALOUD_TEST_JAVA_HOME) { $tasks += "-Pspeakaloud.testJavaHome=$env:SPEAKALOUD_TEST_JAVA_HOME" }
    & '.\gradlew.bat' @tasks --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Android build failed.' }
    $output = Join-Path $PSScriptRoot '..\dist'
    Write-Output "APK: $(Join-Path $output 'Speakaloud-Android.apk')"
} finally {
    Pop-Location
}
