# Run the JavaFX GUI (or run a headless parser check with -Check).
#   .\run.ps1
#   .\run.ps1 -Nmea data\demo.nmea
#   .\run.ps1 -Check
param(
    [string]$Nmea = '',
    [switch]$Check
)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
Push-Location $root
try {
    & (Join-Path $root 'build.ps1')
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    $javaArgs = @(
        "-Djavafx.cachedir=$(Join-Path $root '.javafx-cache')",
        '--module-path', (Join-Path $root 'lib'),
        '--add-modules', 'javafx.controls,javafx.web',
        '--enable-native-access=javafx.graphics,javafx.web,javafx.media',
        '--enable-native-access=ALL-UNNAMED',
        '--sun-misc-unsafe-memory-access=allow',
        '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
        '-cp', "$root\out;$root\lib\jSerialComm-2.11.4.jar",
        'app.Main'
    )
    if ($Check) {
        $javaArgs += '--check'
        if ($Nmea -ne '') { $javaArgs += "--check=$Nmea" }
    } elseif ($Nmea -ne '') {
        $javaArgs += "--file=$Nmea"
    }
    & java @javaArgs
} finally {
    Pop-Location
}
