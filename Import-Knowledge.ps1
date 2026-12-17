[CmdletBinding()]
param([switch] $Ingest)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$jar = Join-Path $PSScriptRoot 'ai-assistant-service\target\ai-assistant-service-1.0.0-SNAPSHOT.jar'
if (!(Test-Path -LiteralPath $jar -PathType Leaf)) { throw 'Package ai-assistant-service first.' }
$mode = if ($Ingest) { '--ingest' } else { '--check' }
# The Java console reads the key without echo. Never put it in a command argument.
& java -Xmx192m '-Dloader.main=com.medislot.ai.rag.KnowledgeIngestion' -cp $jar org.springframework.boot.loader.launch.PropertiesLauncher $mode
if ($LASTEXITCODE -ne 0) {
    Write-Warning "Import stopped. Status $LASTEXITCODE. Check the collection before retrying."
    exit $LASTEXITCODE
}
