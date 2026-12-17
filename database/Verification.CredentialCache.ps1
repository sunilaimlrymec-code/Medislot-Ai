function Get-IsolatedCredentialPath([string] $serverUuid, [int] $port, $account) {
    $schemas = @{
        medislot_p6_patient = 'medislot_phase6_patient'
        medislot_p6_doctor = 'medislot_phase6_doctor'
        medislot_p6_appointment = 'medislot_phase6_appointment'
        medislot_p7_billing = 'medislot_phase7_billing'
    }
    if ($serverUuid -cne 'f0805af8-f4c3-11f1-b4a4-04bf1b742e8b' -or $port -ne 3307 -or
        !$schemas.ContainsKey($account.User) -or $account.Schema -cne $schemas[$account.User]) {
        throw 'Credential caching is restricted to approved isolated runtime MySQL accounts on port 3307.'
    }
    $local = [Environment]::GetFolderPath([Environment+SpecialFolder]::LocalApplicationData)
    if (!$local) { throw 'Windows Local Application Data is unavailable.' }
    $folder = Join-Path $local "MediSlot\verified-mysql\$serverUuid\$port"
    return Join-Path $folder "$($account.User)@127.0.0.1.dpapi"
}

function Confirm-IsolatedMySqlCredential([string] $client, [string] $serverUuid, [int] $port, $account,
    [Security.SecureString] $secret) {
    $null = Get-IsolatedCredentialPath $serverUuid $port $account
    $connection = "--protocol=TCP --host=127.0.0.1 --port=$port --ssl-mode=REQUIRED --user=$($account.User) --database=$($account.Schema)"
    $rows = (Invoke-MySqlQuery $client $connection $secret 'START TRANSACTION READ ONLY;
        SELECT @@server_uuid, @@port, DATABASE(), CURRENT_USER();
        SHOW SESSION STATUS LIKE ''Ssl_cipher'';
        SHOW GRANTS; COMMIT;') -split '\r?\n'
    $identity = @($serverUuid, $port, $account.Schema, "$($account.User)@127.0.0.1") -join [char]9
    if ($rows.Count -lt 3 -or $rows[0] -cne $identity -or $rows[1] -cnotmatch '^Ssl_cipher\t\S+$') {
        throw 'Isolated MySQL identity or TLS verification failed.'
    }
    $schemaGrant = ' ON `?' + [regex]::Escape($account.Schema) + '`?\.\* TO '
    $hasSchemaGrant = $false
    foreach ($grant in $rows[2..($rows.Count - 1)]) {
        if ($grant -match '^GRANT USAGE ON \*\.\* TO ' -and $grant -notmatch 'WITH GRANT OPTION') { continue }
        if ($grant -match 'WITH GRANT OPTION' -or ($grant -replace '\\_', '_') -notmatch $schemaGrant) {
            throw 'Isolated MySQL account has unexpected grants.'
        }
        $hasSchemaGrant = $true
    }
    if (!$hasSchemaGrant) { throw 'Isolated MySQL account is missing its schema grant.' }
}

function Read-IsolatedCredentialBlob([string] $path) {
    if (!(Test-Path -LiteralPath $path -PathType Leaf)) { return }
    try {
        $blob = [IO.File]::ReadAllText($path)
        if ($blob -cnotmatch '^01000000[0-9a-f]+$') { throw 'Unexpected encrypted format.' }
        ConvertTo-SecureString -String $blob -ErrorAction Stop
    } catch {
        Write-Warning 'The cached credential could not be read. Use the masked password prompt.'
    }
}

function Write-IsolatedCredentialBlob([string] $path, [Security.SecureString] $secret, [switch] $RequireWrite) {
    $temporary = "$path.$PID.tmp"
    try {
        $blob = ConvertFrom-SecureString -SecureString $secret -ErrorAction Stop
        # Keyless SecureString conversion uses current-user DPAPI on Windows.
        if ($blob -cnotmatch '^01000000[0-9a-f]+$') { throw 'DPAPI is unavailable.' }
        $null = [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($path))
        [IO.File]::WriteAllText($temporary, $blob)
        if ([IO.File]::Exists($path)) { [IO.File]::Replace($temporary, $path, [NullString]::Value) }
        else { [IO.File]::Move($temporary, $path) }
    } catch {
        if ($RequireWrite) { throw 'Could not write the verified credential to the DPAPI cache.' }
        Write-Warning 'The verified credential could not be cached. It remains available only for this run.'
    } finally {
        if ([IO.File]::Exists($temporary)) {
            Remove-Item -LiteralPath $temporary -Force -ErrorAction SilentlyContinue
        }
    }
}

function Read-VerifiedIsolatedMySqlPassword([string] $client, [string] $serverUuid, [int] $port, $account,
    [switch] $UseCache) {
    $path = Get-IsolatedCredentialPath $serverUuid $port $account
    if ($UseCache) {
        $cached = Read-IsolatedCredentialBlob $path
        if ($cached) {
            $verified = $false
            try {
                Confirm-IsolatedMySqlCredential $client $serverUuid $port $account $cached
                $verified = $true
                Write-Host "Reused verified DPAPI credential for $($account.User)."
                return $cached
            } catch {
                if ($_.Exception.Message -notmatch '^MySQL authentication failed') { throw }
                Write-Host "Cached credential rejected for $($account.User). Enter the current password."
            } finally {
                if (!$verified) { $cached.Dispose() }
            }
        }
    }
    foreach ($attempt in 1,2) {
        $secret = Read-MySqlPassword "$($account.User) on isolated port $port"
        $verified = $false
        try {
            Confirm-IsolatedMySqlCredential $client $serverUuid $port $account $secret
            $verified = $true
            if ($UseCache) { Write-IsolatedCredentialBlob $path $secret }
            return $secret
        } catch {
            if ($_.Exception.Message -notmatch '^MySQL authentication failed') { throw }
            Write-Host "Existing credential rejected for $($account.User), attempt $attempt of 2."
        } finally {
            if (!$verified) { $secret.Dispose() }
        }
    }
}

function Save-RecoveredIsolatedMySqlPassword([string] $client, [string] $serverUuid, [int] $port, $account,
    [Security.SecureString] $secret, [switch] $UseCache) {
    Confirm-IsolatedMySqlCredential $client $serverUuid $port $account $secret
    if ($UseCache) { Write-IsolatedCredentialBlob (Get-IsolatedCredentialPath $serverUuid $port $account) $secret }
}

function Clear-IsolatedMySqlCredential([string] $serverUuid, [int] $port, $account) {
    $path = Get-IsolatedCredentialPath $serverUuid $port $account
    if (Test-Path -LiteralPath $path -PathType Leaf) { Remove-Item -LiteralPath $path -Force -ErrorAction Stop }
}
