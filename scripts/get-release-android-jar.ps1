#requires -Version 7.2
$ErrorActionPreference = 'Stop'
if (-not $env:ANDROID_HOME -or -not $env:RUNNER_TEMP) {
    throw '需要 ANDROID_HOME 和 RUNNER_TEMP / ANDROID_HOME and RUNNER_TEMP are required'
}
$expectedJar = 'd9eb9da824d9e247a352f570f01e1169e725b2954bca9e283a71786c59b59f9a'
$expectedArchive = '37607369a28c5b640b3a7998868d45898ebcb777565a0e85f9acf36f29631d2e'
$jar = Join-Path $env:ANDROID_HOME 'platforms\android-36\android.jar'
if ((Test-Path -LiteralPath $jar -PathType Leaf) -and
    (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -eq $expectedJar) {
    return $jar
}
$dir = Join-Path $env:RUNNER_TEMP ("android-36-r2-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $dir | Out-Null
$archive = Join-Path $dir 'platform-36_r02.zip'
try {
    Invoke-WebRequest -Uri 'https://dl.google.com/android/repository/platform-36_r02.zip' -OutFile $archive
    if ((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash -ne $expectedArchive) {
        throw 'SDK 压缩包 SHA-256 不符 / SDK archive SHA-256 mismatch'
    }
    Expand-Archive -LiteralPath $archive -DestinationPath $dir
    $jar = Join-Path $dir 'android-36\android.jar'
    if ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -ne $expectedJar) {
        throw 'android.jar SHA-256 不符 / android.jar SHA-256 mismatch'
    }
    return $jar
} finally {
    if (Test-Path -LiteralPath $archive -PathType Leaf) {
        Remove-Item -LiteralPath $archive -Force
    }
}
