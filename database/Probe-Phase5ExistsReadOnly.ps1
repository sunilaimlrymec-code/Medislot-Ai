param([switch] $CheckOnly)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'Verification.Process.ps1')
. (Join-Path $PSScriptRoot 'Verification.Phase5.ps1')

$java = Get-Phase5Java
$bin = Split-Path -Parent $java
$javac = Join-Path $bin 'javac.exe'
$jarTool = Join-Path $bin 'jar.exe'
$package = Join-Path $root 'appointment-service/target/appointment-service-1.0.0-SNAPSHOT.jar'
foreach ($file in $javac, $jarTool, $package) {
    if (!(Test-Path -LiteralPath $file -PathType Leaf)) { throw "Required local file is missing: $file" }
}

$build = Join-Path $root 'appointment-service/target/phase5-exists-readonly-probe'
$null = New-Item -ItemType Directory -Path $build -Force
Push-Location $build
try {
    & $jarTool xf $package BOOT-INF/lib BOOT-INF/classes
    if ($LASTEXITCODE -ne 0) { throw 'Could not extract the Appointment package.' }
    $cp = "$build;$build/BOOT-INF/classes;$build/BOOT-INF/lib/*"
    $sources = @('ProbePhase5Exists.java', 'ProbePhase5ExistsReadOnly.java')
    if ($CheckOnly) { $sources += 'TestPhase5ExistsReadOnly.java' }
    $paths = $sources | ForEach-Object { Join-Path $PSScriptRoot $_ }
    & $javac -cp $cp -d $build @paths
    if ($LASTEXITCODE -ne 0) { throw 'Could not compile the repository probe.' }
    if ($CheckOnly) {
        & $java -cp $cp TestPhase5ExistsReadOnly
    } else {
        & $java -cp $cp ProbePhase5ExistsReadOnly
    }
    if ($LASTEXITCODE -ne 0) { throw 'Probe did not complete. See the sanitized result above.' }
} finally { Pop-Location }
