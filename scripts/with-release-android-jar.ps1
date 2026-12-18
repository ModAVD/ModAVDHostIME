#requires -Version 7.2
[CmdletBinding()]
param([Parameter(Mandatory)][scriptblock]$UseJar)

$ErrorActionPreference = 'Stop'
if (-not $env:ANDROID_HOME -or -not $env:RUNNER_TEMP) {
    throw '需要 ANDROID_HOME 和 RUNNER_TEMP / ANDROID_HOME and RUNNER_TEMP are required'
}
$expectedJar = 'd9eb9da824d9e247a352f570f01e1169e725b2954bca9e283a71786c59b59f9a'
# The Google SDK metadata has SHA-1 for platforms;android-36 r2; the archive was
# checked against that entry before computing the pinned SHA-256.
$expectedArchive = '37607369a28c5b640b3a7998868d45898ebcb777565a0e85f9acf36f29631d2e'
$jar = Join-Path $env:ANDROID_HOME 'platforms\android-36\android.jar'
if ((Test-Path -LiteralPath $jar -PathType Leaf) -and
    (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -eq $expectedJar) {
    & $UseJar $jar
    return
}
$runnerRoot = [IO.Path]::TrimEndingDirectorySeparator([IO.Path]::GetFullPath($env:RUNNER_TEMP))
$dir = Join-Path $runnerRoot ("android-36-r2-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $dir | Out-Null
$archive = Join-Path $dir 'platform-36_r02.zip'
try {
    Invoke-WebRequest -Uri 'https://dl.google.com/android/repository/platform-36_r02.zip' -OutFile $archive
    if ((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash -ne $expectedArchive) {
        throw 'SDK 压缩包 SHA-256 不符 / SDK archive SHA-256 mismatch'
    }
    Expand-Archive -LiteralPath $archive -DestinationPath $dir
    $jar = Join-Path $dir 'android-36\android.jar'
    if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) {
        throw '找不到 Android 36 r2 的 android.jar / Android 36 r2 android.jar not found'
    }
    if ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -ne $expectedJar) {
        throw 'android.jar SHA-256 不符 / android.jar SHA-256 mismatch'
    }
    & $UseJar $jar
} finally {
    # Only remove the fresh directory this invocation made under the runner temp.
    $owned = (Resolve-Path -LiteralPath $dir).ProviderPath
    if ([IO.Path]::GetDirectoryName($owned) -ne $runnerRoot) {
        throw '临时 SDK 在 runner 临时目录之外 / refusing to remove SDK outside runner temp'
    }
    Remove-Item -LiteralPath $owned -Recurse -Force
}
