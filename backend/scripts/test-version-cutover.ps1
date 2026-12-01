# Tests the production script without starting or stopping any service.
param([string]$Case)
$ErrorActionPreference = 'Stop'
$scriptPath = Join-Path $PSScriptRoot 'cutover-version-cache.ps1'
$imageId = 'sha256:' + ('1' * 64)
$tag = 'version-platform/rollback:approved'
$readyJson = '{"code":0,"message":"success","data":{"package":{"version":"1"},"hot":null}}'

function docker {
    $command = $args -join ' '
    $calls.Add($command)
    $global:LASTEXITCODE = 0
    if ($command -match 'config --format json') {
        $recovery = $command -match 'rollback\.yml'
        $password = if ($recovery) { 'recovery-fixture' } else { 'new-fixture' }
        if ($scenario -eq 'same-credentials') { $password = 'same-fixture' }
        $masterKey = if ($scenario -eq 'bad-master-key') { 'invalid' } else { [Convert]::ToBase64String([byte[]]::new(32)) }
        $legacyProbe = $recovery -and $scenario -eq 'rollback-legacy'
        $source = if ($legacyProbe) { 'legacy' } else { 'release' }
        $probeOwner = if ($legacyProbe) { 'M-OLD' } else { 'M10001' }
        if ($scenario -eq 'missing-password' -and $recovery) { $global:LASTEXITCODE = 1; return }
        return @{services=@{'backend-1'=@{image=$tag; labels=@{'com.ruoyi.rollback.image-id'=$imageId;'com.ruoyi.rollback.read-source'=$source};
                environment=@{VERSION_PROBE_MERCHANT=$probeOwner;VERSION_PROBE_PLATFORM='ios';VERSION_PROBE_CHANNEL='release/one';
                    APP_AUTH_JWT_SECRET='test-jwt-of-at-least-thirty-two-bytes'; AWS_STORAGE_MASTER_KEY=$masterKey}};
                    redis=@{environment=@{REDIS_PASSWORD_V2=$password}}}} |
                ConvertTo-Json -Depth 8 -Compress
    }
    if ($command -match '^image inspect') {
        if ($scenario -eq 'missing-image') { $global:LASTEXITCODE = 1; return }
        if ($scenario -eq 'wrong-image') { return 'sha256:wrong' }
        return $imageId
    }
    if ($command -match ' up .*redis$' -and $scenario -eq 'wrong-running-image') { $engine.tagChanged=$true }
    if ($command -match ' (up|create) .*backend-1 backend-2 backend-3$') {
        foreach ($node in 'backend-1','backend-2','backend-3') {
            $engine.images["container-$node"] = if ($engine.tagChanged -and $node -eq 'backend-2') { 'sha256:unexpected' } else { $imageId }
            if ($command -match ' up ') { $engine.started.Add($engine.images["container-$node"]) }
        }
    }
    if ($command -match 'ps (?:--all )?-q (backend-[123])') { return "container-$($matches[1])" }
    if ($command -match '^inspect ') {
        $id=$args[-1]
        if ($command -match 'State.Health') { return 'running healthy' }
        if ($command -match 'State.Running') { return "$($engine.images[$id]) false" }
        return $engine.images[$id]
    }
    if ($command -match '^start ') {
        foreach ($id in $args[1..($args.Count-1)]) { $engine.started.Add($engine.images[$id]) }
    }
    if ($command -match 'exec -T mysql') {
        if ($scenario -eq 'no-published-data') { return '0' }
        if ($scenario -eq 'disabled-default' -and $command -match "SET @probe_mode='upgrade'") { return '0' }
        if ($scenario -eq 'rollback-legacy') {
            if ($command -match "SET @probe_mode='rollback-legacy'" -and $command -match "X'4D2D4F4C44'") { return '1' }
            return '0'
        }
        return '1'
    }
    if ($command -match 'ps .*nginx$' -and $scenario -eq 'live-preflight') { return 'live-ingress' }
    if ($command -match 'exec -T (backend-[123])') {
        if ($scenario -eq 'bad-node' -and $matches[1] -eq 'backend-2') { return '{"code":500}' }
        if ($scenario -eq 'empty-node' -and $matches[1] -eq 'backend-3') { return '{"code":0,"message":"success","data":{"package":null,"hot":null}}' }
        return $readyJson
    }
}
function Invoke-RestMethod {
    param($Uri,$Headers,$TimeoutSec,$MaximumRedirection)
    if ($Uri -cne 'http://127.0.0.1/api/v1/version?platform=ios&channel=release%2Fone' -or
            $Headers['X-Merchant-No'] -cne $(if ($scenario -eq 'rollback-legacy') { 'M-OLD' } else { 'M10001' })) {
        throw 'The configured published dimension was not probed.'
    }
    $calls.Add('host ingress query')
    if ($scenario -eq 'bad-ingress') { return @{code=0;message='success';data=@{}} }
    if ($scenario -eq 'live-preflight') { return @{code=40401} }
    return $readyJson | ConvertFrom-Json
}
function Index-OfCall([string]$pattern) {
    for ($i=0; $i -lt $calls.Count; $i++) { if ($calls[$i] -match $pattern) { return $i } }
    return -1
}

$scenarios = @('healthy','rollback','check-only','missing-password','missing-image','wrong-image','bad-node','bad-ingress','empty-node','no-published-data','live-preflight','wrong-running-image','same-credentials','bad-master-key','disabled-default','rollback-legacy')
if ($Case) { if ($Case -notin $scenarios) { throw 'Unknown test case.' }; $scenarios=@($Case) }
foreach ($scenario in $scenarios) {
    $calls = [Collections.Generic.List[string]]::new()
    $engine=@{tagChanged=$false;images=@{};started=[Collections.Generic.List[string]]::new()}
    $failed = $false
    try {
        if ($scenario -in 'rollback','rollback-legacy','wrong-running-image') { & $scriptPath -Rollback }
        elseif ($scenario -eq 'check-only') { & $scriptPath -CheckOnly }
        else { & $scriptPath }
    }
    catch { $failed = $true }
    $shouldFail = $scenario -notin 'healthy','rollback','rollback-legacy','check-only'
    if ($failed -ne $shouldFail) { throw "Unexpected script result in $scenario." }
    $firstStop = Index-OfCall ' stop nginx$'
    $startIngress = Index-OfCall ' up .* nginx$'
    if ($scenario -in 'check-only','missing-password','missing-image','wrong-image','no-published-data','live-preflight','same-credentials','bad-master-key','disabled-default') {
        if ($firstStop -ne -1) { throw "Preflight drained live ingress in $scenario." }
        continue
    }
    $inspect = Index-OfCall '^image inspect'
    if ($inspect -lt 0 -or $firstStop -lt $inspect) { throw 'Rollback identity was not verified before drain.' }
    if ($scenario -in 'bad-node','empty-node','wrong-running-image') {
        if ($startIngress -ne -1) { throw 'An unready backend admitted ingress.' }
        if ($scenario -eq 'wrong-running-image' -and $engine.started.Count -gt 0) { throw 'A rollback entrypoint ran before every image ID was verified.' }
        continue
    }
    foreach ($node in 'backend-1','backend-2','backend-3') {
        $probe = Index-OfCall "exec -T $node"
        if ($probe -lt $firstStop -or $probe -gt $startIngress) { throw "$node was not checked before ingress." }
    }
    if ((Index-OfCall 'host ingress query') -le $startIngress) { throw 'Missing external version query.' }
    if ($scenario -eq 'bad-ingress' -and $calls[$calls.Count-1] -notmatch ' stop nginx$') { throw 'Broken ingress remained open.' }
    if ($scenario -in 'rollback','rollback-legacy') {
        $created=Index-OfCall ' create .*--no-build.*backend-1 backend-2 backend-3$'
        $checked=Index-OfCall '^inspect .*State.Running.*container-backend-3$'
        $started=Index-OfCall '^start container-backend-1 container-backend-2 container-backend-3$'
        if ($created -lt 0 -or $checked -le $created -or $started -le $checked -or $engine.started.Count -ne 3) {
            throw 'Rollback did not inspect all three stopped containers before starting the exact approved IDs.'
        }
    }
}
"All $($scenarios.Count) cutover and rollback scenarios passed."
