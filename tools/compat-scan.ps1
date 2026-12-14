<#
.SYNOPSIS
  Pulse compatibility scan: for each Modrinth mod, start a dedicated server with that mod (and its required
  dependencies), join it with a Pulse dev client, and record whether the live load worked.

.EXAMPLE
  ./tools/compat-scan.ps1 -Slugs iris,modmenu,jade

  Requires: the dev JetBrains Runtime configured for Gradle (see wiki: Building from Source), and an accepted
  Minecraft EULA in core/run-server-scan/eula.txt. Results go to core/run/compat/.
#>
param(
    [Parameter(Mandatory)] [string[]] $Slugs,
    [string] $GameVersion = '26.3',
    [int] $Port = 25567,
    [int] $ServerTimeoutSec = 300,
    [int] $ClientTimeoutSec = 420
)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$serverDir = Join-Path $root 'core/run-server-scan'
$outDir = Join-Path $root 'core/run/compat'
$cache = Join-Path $outDir 'cache'
New-Item -ItemType Directory -Force $outDir, $cache, (Join-Path $serverDir 'mods') | Out-Null
if (-not (Test-Path (Join-Path $serverDir 'eula.txt')) -or -not (Select-String -Quiet -Path (Join-Path $serverDir 'eula.txt') -Pattern 'eula=true')) {
    throw "Accept the Minecraft EULA in $serverDir/eula.txt first (eula=true)."
}
if (-not $env:JAVA_HOME) { throw 'Set JAVA_HOME to a JDK 25 first (Gradle needs Java 25).' }
$headers = @{ 'User-Agent' = 'pulse-compat-scan (github.com/ali975/pulse)' }
$fabricApiId = 'P7dR8mSH'
$loaders = [uri]::EscapeDataString('["fabric"]')
$versions = [uri]::EscapeDataString("[""$GameVersion""]")

function Get-LatestVersion([string] $project) {
    $list = Invoke-RestMethod -Headers $headers "https://api.modrinth.com/v2/project/$project/version?loaders=$loaders&game_versions=$versions"
    if (-not $list) { return $null }
    return $list[0]
}

function Get-Jar($version) {
    $file = $version.files | Where-Object primary | Select-Object -First 1
    if (-not $file) { $file = $version.files[0] }
    $target = Join-Path $cache $file.filename
    if (-not (Test-Path $target) -or (Get-FileHash $target -Algorithm SHA512).Hash.ToLower() -ne $file.hashes.sha512) {
        Invoke-WebRequest -UseBasicParsing -Headers $headers $file.url -OutFile $target
        if ((Get-FileHash $target -Algorithm SHA512).Hash.ToLower() -ne $file.hashes.sha512) {
            Remove-Item $target; throw "SHA-512 mismatch for $($file.filename)"
        }
    }
    return $target
}

# Mod ids that differ from, or are not listed as, their Modrinth project.
$knownSlugs = @{ 'fabric-language-kotlin' = 'fabric-language-kotlin'; 'architectury' = 'architectury-api'; 'cloth-config' = 'cloth-config';
    'cloth-config2' = 'cloth-config'; 'yet_another_config_lib_v3' = 'yacl'; 'geckolib' = 'geckolib'; 'balm' = 'balm'; 'libipn' = 'libipn' }

function Get-DeclaredDepends([string] $jar) {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::OpenRead($jar)
    try {
        $entry = $zip.GetEntry('fabric.mod.json')
        if (-not $entry) { return @() }
        $reader = [IO.StreamReader]::new($entry.Open())
        $json = $reader.ReadToEnd() | ConvertFrom-Json
        $reader.Dispose()
        if (-not $json.depends) { return @() }
        return @($json.depends.PSObject.Properties.Name)
    } finally { $zip.Dispose() }
}

# Mod plus required dependencies (Fabric API is already on server and client).
function Resolve-Jars([string] $slug) {
    $seen = @{}; $jars = [System.Collections.Generic.List[string]]::new(); $names = [System.Collections.Generic.List[string]]::new()
    $queue = [System.Collections.Generic.Queue[string]]::new(); $queue.Enqueue($slug)
    while ($queue.Count -gt 0) {
        $p = $queue.Dequeue()
        if ($seen.ContainsKey($p)) { continue }
        $seen[$p] = $true
        $v = Get-LatestVersion $p
        if (-not $v) { throw "no $GameVersion Fabric version of '$p'" }
        if ($seen.ContainsKey($v.project_id) -and $p -ne $v.project_id) { continue }
        $seen[$v.project_id] = $true
        $label = if ($p -eq $slug) { $p } else { (Invoke-RestMethod -Headers $headers "https://api.modrinth.com/v2/project/$($v.project_id)").slug }
        $jar = Get-Jar $v
        $jars.Add($jar); $names.Add("$label $($v.version_number)")
        foreach ($d in $v.dependencies) {
            if ($d.dependency_type -eq 'required' -and $d.project_id -and $d.project_id -ne $fabricApiId) { $queue.Enqueue($d.project_id) }
        }
        # Modrinth's dependency list is sometimes incomplete; the jar's own fabric.mod.json is authoritative.
        foreach ($id in (Get-DeclaredDepends $jar)) {
            if ($id -in 'minecraft', 'java', 'fabricloader', 'fabric-api', 'fabric', 'pulse' -or $id -like 'fabric-*-v*') { continue }
            if ($knownSlugs.ContainsKey($id)) { $queue.Enqueue($knownSlugs[$id]) }
        }
    }
    return @{ Jars = $jars; Names = $names }
}

function Stop-Matching([string] $pattern) {
    Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object { $_.CommandLine -match $pattern } |
        ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
}

function Wait-Log([string] $log, [string] $pattern, [int] $seconds) {
    $deadline = (Get-Date).AddSeconds($seconds)
    while ((Get-Date) -lt $deadline) {
        Start-Sleep 3
        if (Test-Path $log) {
            $m = Select-String -Path $log -Pattern $pattern -ErrorAction SilentlyContinue | Select-Object -First 1
            if ($m) { return $m.Line }
        }
    }
    return $null
}

$gradle = if ($IsWindows -or $env:OS -eq 'Windows_NT') { '.\gradlew.bat' } else { './gradlew' }
$Slugs = @($Slugs | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
$results = @()
foreach ($slug in $Slugs) {
    $dir = Join-Path $outDir $slug
    if (Test-Path $dir) { Remove-Item $dir -Recurse -Force }
    New-Item -ItemType Directory $dir | Out-Null
    $row = [ordered]@{ slug = $slug; mods = ''; status = ''; detail = ''; load = ''; screenshot = '' }
    Write-Host "== $slug"
    try {
        $set = Resolve-Jars $slug
        $row.mods = ($set.Names -join '; ')
        Get-ChildItem (Join-Path $serverDir 'mods') -Filter *.jar | Remove-Item -Force
        $set.Jars | ForEach-Object { Copy-Item $_ (Join-Path $serverDir 'mods') }

        $serverLog = Join-Path $dir 'server.log'
        Start-Process -WindowStyle Hidden powershell -ArgumentList '-NoProfile', '-Command',
            "Set-Location '$root'; $gradle :core:runServerScan --console=plain *> '$serverLog'"
        $ready = Wait-Log $serverLog 'Done \(|Crash report|BUILD FAILED|Failed to start' $ServerTimeoutSec
        if (-not $ready -or $ready -notmatch 'Done \(') {
            $row.status = 'SERVER-FAIL'
            $row.detail = if ($ready) { $ready.Trim() } else { 'server did not start in time' }
            $err = Select-String -Path $serverLog -Pattern 'Caused by|Exception|incompatible|requires' -ErrorAction SilentlyContinue | Select-Object -First 1
            if ($err) { $row.detail += ' | ' + $err.Line.Trim() }
            continue
        }

        $testDir = (Join-Path $dir 'client') -replace '\\', '/'
        $clientLog = Join-Path $dir 'client.log'
        $jvm = "-Dpulse.test.dir=$testDir -Dpulse.autoTrust=true -Dpulse.test.quit=true -Dpulse.test.ticks=200"
        Start-Process -WindowStyle Hidden powershell -ArgumentList '-NoProfile', '-Command',
            "Set-Location '$root'; $gradle :core:runClient --console=plain '-PpulseArgs=$jvm' '-PpulseProgramArgs=--quickPlayMultiplayer localhost:$Port' *> '$clientLog'"
        $end = Wait-Log $clientLog 'BUILD SUCCESSFUL|BUILD FAILED|fatal error' $ClientTimeoutSec
        Start-Sleep 2
        $result = Select-String -Path $clientLog -Pattern '\[test\] result: (.*)' -ErrorAction SilentlyContinue | Select-Object -First 1
        $crash = Select-String -Path $clientLog -Pattern 'Crash report|fatal error|Reported exception|Unreported exception' -ErrorAction SilentlyContinue | Select-Object -First 1
        $cause = Select-String -Path $clientLog -Pattern '^Caused by: |^\S*Exception: ' -ErrorAction SilentlyContinue | Select-Object -First 1
        $shot = Get-ChildItem (Join-Path $dir 'client/screenshots') -Filter 'shot-join.png' -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($shot) { $row.screenshot = $shot.FullName.Substring($root.Length + 1) }
        if ($result) { $row.load = $result.Matches[0].Groups[1].Value }
        if (-not $end) { $row.status = 'FAIL'; $row.detail = 'client timed out' }
        elseif ($crash) { $row.status = 'FAIL'; $row.detail = $crash.Line.Trim() }
        elseif (-not $result) { $row.status = 'FAIL'; $row.detail = 'no join result' }
        elseif ($row.load -notmatch '^ok: ' -or $row.load -match '[1-9]\d* errors') { $row.status = 'PARTIAL'; $row.detail = $row.load }
        else { $row.status = 'OK' }
        if ($row.status -ne 'OK' -and $cause) { $row.detail += ' | ' + $cause.Line.Trim() }
    } catch {
        $row.status = 'SCAN-ERROR'; $row.detail = $_.Exception.Message
    } finally {
        Stop-Matching ([regex]::Escape(($dir -replace '\\', '/')))
        Stop-Matching 'run-server-scan|runServerScan'
        Start-Sleep 3
        $results += [pscustomobject]$row
        Write-Host "   $($row.status) $($row.detail)"
        $results | ConvertTo-Json -Depth 3 | Set-Content (Join-Path $outDir 'results.json') -Encoding utf8
    }
}
$md = @('| Mod | Result | Details |', '|---|---|---|')
foreach ($r in $results) { $md += "| $($r.mods) | $($r.status) | $(($r.detail -replace '\|', '/').Substring(0, [Math]::Min(160, $r.detail.Length))) |" }
$md | Set-Content (Join-Path $outDir 'results.md') -Encoding utf8
$results | Format-Table slug, status -AutoSize
