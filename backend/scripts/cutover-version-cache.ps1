[CmdletBinding()]
param([switch]$Rollback, [switch]$CheckOnly)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$forward = @('compose', '-f', (Join-Path $root 'docker-compose.prod.yml'))
$recovery = $forward + @('-f', (Join-Path $root 'docker-compose.rollback.yml'))
$deployment = if ($Rollback) { $recovery } else { $forward }
$backends = @('backend-1','backend-2','backend-3')

. (Join-Path $PSScriptRoot 'verified-rollback-containers.ps1')

function Assert-RollbackImage {
    $actual = Invoke-VersionDocker image inspect --format '{{.Id}}' $rollbackTag
    if ($actual -cne $rollbackId) { throw 'The local rollback image differs from the rehearsed SHA-256 ID.' }
}

function Assert-VersionResponse($value) {
    if ($null -eq $value -or ($value.code -isnot [long] -and $value.code -isnot [int]) -or
        $value.code -ne 0 -or $value.message -cne 'success' -or $null -eq $value.data -or
        $null -eq $value.data.PSObject.Properties['package'] -or $null -eq $value.data.PSObject.Properties['hot'] -or
        ([string]::IsNullOrWhiteSpace($value.data.package.version) -and [string]::IsNullOrWhiteSpace($value.data.hot.version))) {
        throw 'The public version endpoint did not return its successful compatibility response.'
    }
}

function Assert-PublishedSample {
    # Hex literals keep sample values out of SQL syntax, irrespective of SQL mode.
    $query = foreach ($name in 'merchant','platform','channel') {
        $hex = [Convert]::ToHexString([Text.Encoding]::UTF8.GetBytes($sample[$name]))
        "SET @probe_$name=CONVERT(X'$hex' USING utf8mb4);"
    }
    $query += "SET @probe_mode='$probeMode';"
    $query += Get-Content -LiteralPath (Join-Path $root 'docker/health/check-version-data.sql') -Raw
    $available = Invoke-VersionDocker @forward exec -T mysql sh -ec 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -u "$MYSQL_USER" -D "$MYSQL_DATABASE" -B -N -e "$1"' probe ($query -join "`n")
    if ("$available".Trim() -cne '1') { throw 'The configured merchant, platform and channel have no visible published version.' }
}

function Assert-PublicVersion {
    $platform = [Uri]::EscapeDataString($sample.platform)
    $channel = [Uri]::EscapeDataString($sample.channel)
    $public = Invoke-RestMethod -Uri "http://127.0.0.1/api/v1/version?platform=$platform&channel=$channel" `
        -Headers @{'X-Merchant-No'=$sample.merchant} -TimeoutSec 8 -MaximumRedirection 0
    Assert-VersionResponse $public
}

# Compose resolves its own .env quoting and precedence. Keep the models in
# memory and emit only gate results, never the rendered model or credentials.
$candidateModel = ((Invoke-VersionDocker @forward config --format json) -join "`n") | ConvertFrom-Json
$rollbackModel = ((Invoke-VersionDocker @recovery config --format json) -join "`n") | ConvertFrom-Json
$candidatePassword = $candidateModel.services.redis.environment.REDIS_PASSWORD_V2
$recoveryPassword = $rollbackModel.services.redis.environment.REDIS_PASSWORD_V2
if ([string]::IsNullOrWhiteSpace($candidatePassword) -or [string]::IsNullOrWhiteSpace($recoveryPassword) -or
        $candidatePassword -ceq $recoveryPassword) { throw 'Set two distinct nonempty Redis credentials.' }
$rollbackService = $rollbackModel.services.'backend-1'
$rollbackTag = $rollbackService.image
$rollbackId = $rollbackService.labels.'com.ruoyi.rollback.image-id'
if ($rollbackTag -notmatch ':[A-Za-z0-9_][A-Za-z0-9_.-]*$' -or $rollbackTag -match ':latest$' -or
        $rollbackId -cnotmatch '^sha256:[0-9a-f]{64}$') { throw 'Set an explicit rollback tag and its rehearsed SHA-256 image ID.' }
$readSource = $rollbackService.labels.'com.ruoyi.rollback.read-source'
if ($readSource -cnotin 'legacy','release') { throw 'Set the rehearsed rollback read source to legacy or release.' }
$probeMode = if ($Rollback) { "rollback-$readSource" } else { 'upgrade' }
$settings = if ($Rollback) { $rollbackService.environment } else { $candidateModel.services.'backend-1'.environment }
if ([string]::IsNullOrWhiteSpace($settings.APP_AUTH_JWT_SECRET) -or
        [Text.Encoding]::UTF8.GetByteCount($settings.APP_AUTH_JWT_SECRET) -lt 32) { throw 'A JWT signing secret of at least 32 bytes is required.' }
# Java's basic Base64 decoder accepts either form of the final padding.
if ($settings.AWS_STORAGE_MASTER_KEY -cnotmatch '\A[A-Za-z0-9+/]{43}=?\z') {
    throw 'The storage credential key must be a Base64-encoded 32-byte value.'
}
$sample = @{merchant=$settings.VERSION_PROBE_MERCHANT; platform=$settings.VERSION_PROBE_PLATFORM; channel=$settings.VERSION_PROBE_CHANNEL}
foreach ($dimension in $sample.Values) {
    if ([string]::IsNullOrWhiteSpace($dimension) -or $dimension -match '[\r\n]') { throw 'Configure all three readiness dimensions.' }
}
Assert-RollbackImage
Invoke-VersionDocker run --rm --network none --entrypoint sh $rollbackId -ec 'for tool in wget od awk grep; do command -v "$tool" >/dev/null || exit 1; done; test -s /app/app.jar'
Assert-PublishedSample
if (!$Rollback -and (Invoke-VersionDocker @forward ps --status running -q nginx)) { Assert-PublicVersion }
if ($CheckOnly) { Write-Output 'Deployment settings, the sample publication and the pinned rollback artifact passed preflight.'; return }
if (!$Rollback) {
    Invoke-VersionDocker @forward build @backends
    Assert-RollbackImage
    Assert-PublishedSample
}

Invoke-VersionDocker @deployment stop nginx
try {
    Invoke-VersionDocker @deployment stop @backends
    Invoke-VersionDocker @deployment up -d --wait mysql
    Invoke-VersionDocker @deployment up -d --no-deps --force-recreate --wait redis
    if ($Rollback) { Start-VerifiedRollbackBackends -Compose $deployment -Services $backends -ExpectedImage $rollbackId }
    else { Invoke-VersionDocker @deployment up -d --no-build --pull never --wait --wait-timeout 300 @backends }
    foreach ($node in $backends) {
        $json = Invoke-VersionDocker @deployment exec -T $node sh /opt/version/check-version.sh http://127.0.0.1:8080 --json
        Assert-VersionResponse (($json -join "`n") | ConvertFrom-Json)
    }
    Invoke-VersionDocker @deployment up -d --no-deps --wait --wait-timeout 90 nginx
    Assert-PublicVersion
} catch {
    $failure = $_
    try { Invoke-VersionDocker @deployment stop nginx }
    catch { throw "Deployment failed and stopping nginx could not be confirmed. Check ingress on this host." }
    throw $failure
}
Write-Output 'All three backends and the published nginx version endpoint passed.'
