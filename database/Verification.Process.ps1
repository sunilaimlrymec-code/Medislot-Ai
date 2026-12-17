. (Join-Path $PSScriptRoot 'Verification.CredentialCache.ps1')

function Resolve-Executable([string] $name, [string] $preferredPath) {
    $candidates = @($preferredPath)
    $candidates += @(Get-Command -Name $name -CommandType Application -All -ErrorAction SilentlyContinue |
        Select-Object -ExpandProperty Source)
    foreach ($candidate in $candidates) {
        if (!$candidate -or $candidate -notmatch '^(?:[A-Za-z]:[\\/]|\\\\)') { continue }
        $file = Get-Item -LiteralPath $candidate -ErrorAction SilentlyContinue
        if ($file -isnot [System.IO.FileInfo]) { continue }
        # Oracle's PATH entry may be a link to another java.exe.
        $target = @($file.Target) | Select-Object -First 1
        if ($target -and $target -match '^(?:[A-Za-z]:[\\/]|\\\\)') {
            $targetFile = Get-Item -LiteralPath $target -ErrorAction SilentlyContinue
            if ($targetFile -is [System.IO.FileInfo]) { return $targetFile.FullName }
        }
        return $file.FullName
    }
    throw "Cannot find a valid absolute path to $name. Check JAVA_HOME and PATH."
}

function New-ExecutableStartInfo([string] $executable, [string] $arguments) {
    $info = [System.Diagnostics.ProcessStartInfo]::new()
    $info.FileName = $executable
    $info.Arguments = $arguments
    $info.WorkingDirectory = $root
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true

    foreach ($key in @($info.EnvironmentVariables.Keys)) {
        if ($key -match '^(SPRING_|(PATIENT|DOCTOR|APPOINTMENT|BILLING)_DB_|MEDISLOT_|JWT_SIGNING_KEY$|JDK_JAVA_OPTIONS$|JAVA_TOOL_OPTIONS$|_JAVA_OPTIONS$|LOADER_)') {
            $info.EnvironmentVariables.Remove($key)
        }
    }
    return $info
}

function Get-ExecutableVersion([string] $executable, [string] $versionArgument) {
    $info = New-ExecutableStartInfo $executable $versionArgument
    try {
        $process = [System.Diagnostics.Process]::Start($info)
    } catch {
        throw "Could not launch '$executable'. $($_.Exception.GetBaseException().Message)"
    }
    try {
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        if (!$process.WaitForExit(15000)) { throw "Version check timed out for '$executable'." }
        if ($process.ExitCode -ne 0) { throw "Version check failed for '$executable' (exit $($process.ExitCode))." }
        return $stdout.GetAwaiter().GetResult() + $stderr.GetAwaiter().GetResult()
    } finally {
        try { Stop-OwnedProcess $process } finally { $process.Dispose() }
    }
}

function Read-MySqlPassword([string] $username) {
    $secret = Read-Host "MySQL password for $username" -AsSecureString
    if (!$secret.Length) {
        $secret.Dispose()
        throw "No password entered for $username."
    }
    return $secret
}

function Set-ChildPassword($info, [string] $variable, [Security.SecureString] $secret) {
    $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secret)
    try {
        $info.EnvironmentVariables[$variable] = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer)
    }
}

function Stop-OwnedProcess([System.Diagnostics.Process] $process) {
    if (!$process.HasExited) {
        $process.Kill()
        if (!$process.WaitForExit(5000)) { throw "Temporary Java process $($process.Id) did not stop." }
    }
}

function Invoke-MySqlTool([string] $exe, [string] $arguments, [Security.SecureString] $secret, [string] $sql = '') {
    $info = New-ExecutableStartInfo $exe $arguments
    $info.RedirectStandardInput = $true
    $info.StandardOutputEncoding = [Text.Encoding]::UTF8
    $info.EnvironmentVariables.Remove('MYSQL_PWD')
    # This client reads .mylogin.cnf even with --no-defaults, and rejects --no-login-paths.
    # Point it at an absent file below a path that is already a file.
    $info.EnvironmentVariables['MYSQL_TEST_LOGIN_FILE'] = Join-Path $exe '.mylogin.cnf'
    if ($secret) { Set-ChildPassword $info 'MYSQL_PWD' $secret }
    try { $process = [Diagnostics.Process]::Start($info) }
    finally { $info.EnvironmentVariables.Remove('MYSQL_PWD') }
    try {
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        $inputFailed = $false
        try {
            if ($sql.Length) {
                $bytes = [Text.Encoding]::UTF8.GetBytes($sql + "`n")
                $process.StandardInput.BaseStream.Write($bytes, 0, $bytes.Length)
            }
        } catch [IO.IOException] {
            $inputFailed = $true
        } finally {
            try { $process.StandardInput.Close() } catch [IO.IOException] { $inputFailed = $true }
        }
        if (!$process.WaitForExit(30000)) { throw 'MySQL connection or query timed out.' }
        $diagnostic = $stderr.GetAwaiter().GetResult()
        if ($process.ExitCode -ne 0) {
            $code = [regex]::Match($diagnostic, 'ERROR\s+(\d{3,5})\b').Groups[1].Value
            switch -Regex ($code) {
                '^(1045|1130|1698)$' { throw "MySQL authentication failed (error $code)." }
                '^(1044|1142|1143|1227|1370)$' { throw "MySQL permission denied (error $code)." }
                '^(1049|1054|1146)$' { throw "Fixture validation failed. Required MySQL object missing (error $code)." }
                '^(2002|2003|2005|2026|2059|2061)$' { throw "MySQL connection or TLS negotiation failed (error $code)." }
                '^\d+$' { throw "MySQL rejected the operation (error $code)." }
                default {
                    if ($diagnostic -match 'unknown option|unknown variable') { throw 'MySQL client rejected a command-line option (MYSQL_CLIENT_OPTION).' }
                    throw "MySQL client failed (exit $($process.ExitCode))."
                }
            }
        }
        if ($inputFailed) { throw 'MySQL client closed its SQL input early (MYSQL_CLIENT_STDIN).' }
        return $stdout.GetAwaiter().GetResult().Trim()
    } finally {
        try { Stop-OwnedProcess $process } finally { $process.Dispose() }
    }
}

function Invoke-MySqlQuery([string] $client, [string] $connection, [Security.SecureString] $secret, [string] $statement) {
    Invoke-MySqlTool $client "--no-defaults --connect-timeout=3 --local-infile=0 --default-character-set=utf8mb4 --batch --raw --skip-column-names $connection" $secret $statement
}

function Password-Literal([Security.SecureString] $secret) {
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secret)
    try {
        $value = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
        if ($value -match '[\x00-\x1f\x7f]') { throw 'Passwords cannot contain control characters.' }
        return "'" + $value.Replace("'", "''") + "'"
    } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
}

function Assert-IsolatedRoot([string] $client, [string] $memory, [Security.SecureString] $secret, [string] $expectedUuid, [string] $mainUuid, [string] $data) {
    $identity = Invoke-MySqlQuery $client $memory $secret 'START TRANSACTION READ ONLY; SELECT @@server_uuid, @@port, @@datadir, CURRENT_USER(); COMMIT;'
    $uuid, $port, $directory, $principal = $identity -split "`t"
    if ($uuid -cne $expectedUuid -or $uuid -ceq $mainUuid -or $port -ne '3307' -or
        !$directory -or $directory.Replace('/', '\').TrimEnd('\') -ne $data.TrimEnd('\') -or $principal -cne 'root@localhost') {
        throw 'Server identity mismatch. No account operation was performed.'
    }
}

function Reset-Phase6PatientPassword([string] $client, [string] $expectedUuid, [string] $mainUuid, $patient,
        [Security.SecureString] $rootSecret, [DateTime] $writeDeadlineUtc = [DateTime]::MaxValue) {
    Reset-IsolatedRuntimePassword $client $expectedUuid $mainUuid $patient $rootSecret $writeDeadlineUtc
}

function Reset-IsolatedRuntimePassword([string] $client, [string] $expectedUuid, [string] $mainUuid, $account,
        [Security.SecureString] $rootSecret, [DateTime] $writeDeadlineUtc = [DateTime]::MaxValue) {
    $kind = switch -CaseSensitive ($account.User) {
        'medislot_p6_patient' { if ($account.Schema -ceq 'medislot_phase6_patient') { 'PATIENT' } }
        'medislot_p6_doctor' { if ($account.Schema -ceq 'medislot_phase6_doctor') { 'DOCTOR' } }
        'medislot_p6_appointment' { if ($account.Schema -ceq 'medislot_phase6_appointment') { 'APPOINTMENT' } }
        'medislot_p6_migration' { if ($account.Schema -ceq 'medislot_phase6_appointment') { 'APPOINTMENT MIGRATOR' } }
        'medislot_p7_billing' { if ($account.Schema -ceq 'medislot_phase7_billing') { 'BILLING' } }
    }
    if (!$kind -or $expectedUuid -cne 'f0805af8-f4c3-11f1-b4a4-04bf1b742e8b') {
        throw 'Unexpected isolated account or server for guarded credential recovery.'
    }
    $data = Join-Path $env:LOCALAPPDATA 'MediSlot-Phase6\data'
    $memory = '--protocol=MEMORY --shared-memory-base-name=MediSlotPhase6Setup --user=root'
    if (!$rootSecret) { $rootSecret = Read-Secret 'Existing isolated MySQL root password' }
    Assert-IsolatedRoot $client $memory $rootSecret $expectedUuid $mainUuid $data
    Write-Host "PASS: isolated root session verified on port 3307, UUID $expectedUuid."

    $principal = "'$($account.User)'@'127.0.0.1'"
    $accountSql = "START TRANSACTION READ ONLY; SELECT plugin, ssl_type, account_locked, password_expired FROM mysql.user WHERE User='$($account.User)' AND Host='127.0.0.1'; COMMIT;"
    $accountBefore = Invoke-MySqlQuery $client $memory $rootSecret $accountSql
    $plugin, $ssl, $locked, $expired = $accountBefore -split "`t"
    if ($plugin -cnotmatch '^[a-z][a-z0-9_]*$' -or $ssl -cne 'ANY' -or $locked -cne 'N' -or $expired -cne 'N') {
        throw "Unexpected isolated $kind account configuration."
    }
    $grantsSql = "START TRANSACTION READ ONLY; SHOW GRANTS FOR $principal; COMMIT;"
    $grantsBefore = Invoke-MySqlQuery $client $memory $rootSecret $grantsSql
    $scope = ' ON `?' + [regex]::Escape($account.Schema) + '`?\.\* TO '
    $scoped = $false
    foreach ($grant in ($grantsBefore -split '\r?\n')) {
        if ($grant -match '^GRANT USAGE ON \*\.\* TO ' -and $grant -notmatch 'WITH GRANT OPTION') { continue }
        if ($grant -match 'WITH GRANT OPTION' -or ($grant -replace '\\_', '_') -notmatch $scope) {
            throw "Unexpected grants for the isolated $kind account. No password change was made."
        }
        $scoped = $true
    }
    if (!$scoped) { throw "Missing isolated $kind schema grant. No password change was made." }
    $phrase = "RESET ISOLATED $kind PASSWORD"
    if ((Read-Host "Type $phrase to change only $principal on port 3307") -cne $phrase) { return }

    $newPassword = Read-Secret "New isolated $kind MySQL password"
    $confirmation = Read-Secret "Confirm new isolated $kind MySQL password"
    $literal = Password-Literal $newPassword
    try {
        if ($literal -cne (Password-Literal $confirmation)) {
            throw 'Password confirmation does not match. No change was made.'
        }
        Assert-IsolatedRoot $client $memory $rootSecret $expectedUuid $mainUuid $data
        if ([DateTime]::UtcNow -ge $writeDeadlineUtc) {
            throw 'The approved slot is too close to start. No password change was made.'
        }
        $null = Invoke-MySqlQuery $client $memory $rootSecret "SET SESSION sql_mode='NO_BACKSLASH_ESCAPES'; ALTER USER $principal IDENTIFIED WITH $plugin BY $literal;"
    } finally {
        $literal = $null
    }

    if ((Invoke-MySqlQuery $client $memory $rootSecret $accountSql) -cne $accountBefore -or
        (Invoke-MySqlQuery $client $memory $rootSecret $grantsSql) -cne $grantsBefore) {
        throw "Unexpected $kind account metadata or grants after password change."
    }
    $connection = "--protocol=TCP --host=127.0.0.1 --port=3307 --ssl-mode=REQUIRED --user=$($account.User) --database=$($account.Schema)"
    $actual = Invoke-MySqlQuery $client $connection $newPassword 'START TRANSACTION READ ONLY; SELECT @@server_uuid, @@port, DATABASE(), CURRENT_USER(); COMMIT;'
    if ($actual -cne "$expectedUuid`t3307`t$($account.Schema)`t$($account.User)@127.0.0.1") {
        throw "Server identity mismatch during the corrected $kind login."
    }
    Write-Host "PASS: isolated $kind TLS login verified with the new password. Grants and TLS requirements match the preflight."
    return $newPassword
}
