# Compile the project.
#   .\build.ps1
#   .\build.ps1 -Run
param(
    [switch]$Run
)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
Push-Location $root
try {
    $out = Join-Path $root 'out'
    Remove-Item -Recurse -Force $out -ErrorAction SilentlyContinue
    New-Item -ItemType Directory -Force -Path $out | Out-Null

    $sources = @(Get-ChildItem -Recurse -Filter *.java (Join-Path $root 'src') | ForEach-Object FullName)
    Write-Host "Compiling $($sources.Count) source files..."
    & javac --release 17 -encoding UTF-8 `
        --module-path (Join-Path $root 'lib') `
        --add-modules javafx.controls,javafx.web `
        -cp (Join-Path $root 'lib\jSerialComm-2.11.4.jar') `
        -d $out @sources
    if ($LASTEXITCODE -ne 0) { throw 'javac failed' }
    Write-Host 'Build OK.'

    if ($Run) {
        $cp = "$out;$root\lib\jSerialComm-2.11.4.jar"
        & java "-Djavafx.cachedir=$(Join-Path $root '.javafx-cache')" `
            --module-path (Join-Path $root 'lib') `
            --add-modules javafx.controls,javafx.web `
            --enable-native-access=javafx.graphics,javafx.web,javafx.media `
            --enable-native-access=ALL-UNNAMED `
            --sun-misc-unsafe-memory-access=allow `
            -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 `
            -cp $cp app.Main
    }
} finally {
    Pop-Location
}
