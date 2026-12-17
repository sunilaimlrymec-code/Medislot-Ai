function Assert-Phase5PortsFree([int[]] $ports = @(8080..8083)) {
    $listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
    $occupied = @($listeners | Where-Object { $_.Port -in $ports } | Select-Object -ExpandProperty Port -Unique)
    if ($occupied.Count) { throw "Occupied ports: $($occupied -join ', ')." }
}

function Get-Phase5Java {
    $preferred = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' }
    $executable = Resolve-Executable 'java.exe' $preferred
    if ((Get-ExecutableVersion $executable '-version') -notmatch '(?m)\bversion "25(?:[.+-]|")') {
        throw 'Java 25 is required. Check JAVA_HOME and PATH.'
    }
    return $executable
}

function Open-Phase5Jar([string] $module) {
    $jar = Join-Path $root "$module/target/$module-1.0.0-SNAPSHOT.jar"
    if (!(Test-Path -LiteralPath $jar -PathType Leaf)) {
        throw "Missing $module JAR. Run .\mvnw.cmd clean verify first."
    }
    $archive = [IO.Compression.ZipFile]::OpenRead($jar)
    if (!$archive.GetEntry('org/springframework/boot/loader/launch/JarLauncher.class') -or
            !$archive.GetEntry('BOOT-INF/classes/application.yml')) {
        $archive.Dispose()
        throw "$module is missing the Spring Boot launcher or application configuration."
    }
    return $archive
}

function Assert-Phase5PackagedMigrations($archive, [string] $module) {
    $source = Join-Path $root "$module/src/main/resources/db/migration"
    if (!(Test-Path -LiteralPath $source -PathType Container)) { return }
    $files = @(Get-ChildItem -LiteralPath $source -Filter '*.sql' -File)
    $entries = @($archive.Entries | Where-Object { $_.FullName -like 'BOOT-INF/classes/db/migration/*.sql' })
    if ($files.Count -ne $entries.Count) { throw "Packaged migration count differs for $module. Rebuild the JAR." }
    foreach ($file in $files) {
        $entry = $archive.GetEntry("BOOT-INF/classes/db/migration/$($file.Name)")
        if (!$entry) { throw "Missing packaged migration for $module. Rebuild the JAR." }
        $stream = $entry.Open()
        try {
            $packed = (Get-FileHash -InputStream $stream -Algorithm SHA256).Hash
            if ($packed -cne (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash) {
                throw "Packaged migration differs from source for $module. Rebuild the JAR."
            }
        } finally {
            $stream.Dispose()
        }
    }
}

function New-Phase5JavaInfo([string] $arguments) {
    $info = New-ExecutableStartInfo $java $arguments
    foreach ($name in @($info.EnvironmentVariables.Keys)) {
        if ($name -match '^(LOGGING_|MANAGEMENT_|SERVER_|(?:PATIENT|DOCTOR|APPOINTMENT)_SERVICE_URL$|DOCTOR_(?:IDENTITY|PUBLICATION)_TOKEN$|PHASE5_)') {
            $info.EnvironmentVariables.Remove($name)
        }
    }
    return $info
}
