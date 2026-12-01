# Tests the production script without starting or stopping any service.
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
        if ($scenario -eq 'missing-password' -and $recovery) { $global:LASTEXITCODE = 1; return }
        return @{services=@{'backend-1'=@{image=$tag; labels=@{'com.ruoyi.rollback.image-id'=$imageId};
                environment=@{VERSION_PROBE_MERCHANT='M10001';VERSION_PROBE_PLATFORM='ios';VERSION_PROBE_CHANNEL='release/one';
                    APP_AUTH_JWT_SECRET='test-jwt-of-at-least-thirty-two-bytes'; AWS_STORAGE_MASTER_KEY=$masterKey}};
                    redis=@{environment=@{REDIS_PASSWORD_V2=$password}}}} |
                ConvertTo-Json -Depth 8 -Compress
    }
    if ($command -match '^image inspect') {
        if ($scenario -eq 'missing-image') { $global:LASTEXITCODE = 1; return }
        if ($scenario -eq 'wrong-image') { return 'sha256:wrong' }
        return $imageId
    }
    if ($command -match 'ps -q (backend-[123])') { return "container-$($matches[1])" }
    if ($command -match '^inspect ') {
        if ($scenario -eq 'wrong-running-image' -and $command -match 'container-backend-2$') { return 'sha256:unexpected' }
        return $imageId
    }
    if ($command -match 'exec -T mysql') {
        if ($scenario -eq 'no-published-data') { return '0' }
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
            $Headers['X-Merchant-No'] -cne 'M10001') { throw 'The configured published dimension was not probed.' }
    $calls.Add('host ingress query')
    if ($scenario -eq 'bad-ingress') { return @{code=0;message='success';data=@{}} }
    if ($scenario -eq 'live-preflight') { return @{code=40401} }
    return $readyJson | ConvertFrom-Json
}
function Index-OfCall([string]$pattern) {
    for ($i=0; $i -lt $calls.Count; $i++) { if ($calls[$i] -match $pattern) { return $i } }
    return -1
}

foreach ($scenario in 'healthy','rollback','check-only','missing-password','missing-image','wrong-image','bad-node','bad-ingress','empty-node','no-published-data','live-preflight','wrong-running-image','same-credentials','bad-master-key') {
    $calls = [Collections.Generic.List[string]]::new()
    $failed = $false
    try {
        if ($scenario -in 'rollback','wrong-running-image') { & $scriptPath -Rollback }
        elseif ($scenario -eq 'check-only') { & $scriptPath -CheckOnly }
        else { & $scriptPath }
    }
    catch { $failed = $true }
    $shouldFail = $scenario -notin 'healthy','rollback','check-only'
    if ($failed -ne $shouldFail) { throw "Unexpected script result in $scenario." }
    $firstStop = Index-OfCall ' stop nginx$'
    $startIngress = Index-OfCall ' up .* nginx$'
    if ($scenario -in 'check-only','missing-password','missing-image','wrong-image','no-published-data','live-preflight','same-credentials','bad-master-key') {
        if ($firstStop -ne -1) { throw "Preflight drained live ingress in $scenario." }
        continue
    }
    $inspect = Index-OfCall '^image inspect'
    if ($inspect -lt 0 -or $firstStop -lt $inspect) { throw 'Rollback identity was not verified before drain.' }
    if ($scenario -in 'bad-node','empty-node','wrong-running-image') {
        if ($startIngress -ne -1) { throw 'An unready backend admitted ingress.' }
        continue
    }
    foreach ($node in 'backend-1','backend-2','backend-3') {
        $probe = Index-OfCall "exec -T $node"
        if ($probe -lt $firstStop -or $probe -gt $startIngress) { throw "$node was not checked before ingress." }
    }
    if ((Index-OfCall 'host ingress query') -le $startIngress) { throw 'Missing external version query.' }
    if ($scenario -eq 'bad-ingress' -and $calls[$calls.Count-1] -notmatch ' stop nginx$') { throw 'Broken ingress remained open.' }
    if ($scenario -eq 'rollback' -and (Index-OfCall ' up .*--no-build.*backend-1 backend-2 backend-3$') -lt 0) {
        throw 'Rollback did not use the retained images.'
    }
}
'All fourteen cutover and rollback scenarios passed.'
