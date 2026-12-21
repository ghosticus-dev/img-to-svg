param([string[]]$Images = @())
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$zip = Join-Path $root 'build\dist\Img-to-SVG-Windows-x64.zip'
$dir = Join-Path $root "build\portable checks\$([guid]::NewGuid())"
Expand-Archive -LiteralPath $zip -DestinationPath $dir
$exe = Join-Path $dir 'Img-to-SVG\Img-to-SVG.exe'
$report = Join-Path $dir 'report'
$paths = foreach ($image in $Images) { '"' + (Resolve-Path -LiteralPath $image).Path + '"' }
$oldPath = $env:Path
$oldJava = $env:JAVA_HOME
try {
    $env:JAVA_HOME = $null
    $env:Path = "$env:SystemRoot\System32;$env:SystemRoot"
    $process = Start-Process -FilePath $exe -ArgumentList (@('--self-check', ('"' + $report + '"')) + @($paths)) -WindowStyle Hidden -Wait -PassThru
    $result = Get-Content -Raw -LiteralPath (Join-Path $report 'self-check.txt')
    $result
    if ($process.ExitCode -ne 0 -or $result -notmatch 'RESULT: PASSED') { throw 'Portable verification failed.' }
    "Report saved in $report"
} finally {
    $env:Path = $oldPath
    $env:JAVA_HOME = $oldJava
}
