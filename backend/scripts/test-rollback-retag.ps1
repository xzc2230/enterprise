# Uses the same container create/inspect/start path as production. The two
# locally cached integration-test images provide distinct immutable image IDs.
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'verified-rollback-containers.ps1')
$project = 'vp-retag-' + [Guid]::NewGuid().ToString('N')
$tag = "${project}:fixture"
$manifest = Join-Path ([IO.Path]::GetTempPath()) "$project.yml"
$compose = @('compose','-p',$project,'-f',$manifest)
$services = @('backend-1','backend-2','backend-3')
$approved = Invoke-VersionDocker image inspect --format '{{.Id}}' redis:7-alpine
$other = Invoke-VersionDocker image inspect --format '{{.Id}}' mysql:8.0
if ($approved -eq $other) { throw 'The fixture requires two distinct cached image IDs.' }
@"
services:
  backend-1: &backend
    image: $tag
    pull_policy: never
    tmpfs: [/data, /var/lib/mysql]
    entrypoint: ["sh","-ec","touch /tmp/test-startup-migration && exec sleep 60"]
    healthcheck:
      test: ["CMD","test","-f","/tmp/test-startup-migration"]
      interval: 1s
      timeout: 2s
      retries: 4
  backend-2: *backend
  backend-3: *backend
"@ | Set-Content -LiteralPath $manifest -Encoding utf8NoBOM
$tagCreated = $false
try {
    Invoke-VersionDocker image tag $approved $tag
    $tagCreated = $true
    if ((Invoke-VersionDocker image inspect --format '{{.Id}}' $tag) -cne $approved) { throw 'Fixture preflight failed.' }
    Invoke-VersionDocker image tag $other $tag
    $rejected = $false
    try { Start-VerifiedRollbackBackends -Compose $compose -Services $services -ExpectedImage $approved }
    catch { if ($_.Exception.Message -notlike 'Unapproved or running rollback container*') { throw }; $rejected=$true }
    if (!$rejected) { throw 'A retagged image passed the rollback gate.' }
    foreach ($node in $services) {
        $id = Invoke-VersionDocker @compose ps --all -q $node
        $state = Invoke-VersionDocker inspect --format '{{.Image}} {{.State.Status}} {{.State.StartedAt}}' $id
        if ($state -cne "$other created 0001-01-01T00:00:00Z") { throw "The unapproved entrypoint executed on $node." }
        if ((Invoke-VersionDocker diff $id) -match '/tmp/test-startup-migration') { throw 'An unapproved startup migration ran.' }
    }
    Invoke-VersionDocker image tag $approved $tag
    Start-VerifiedRollbackBackends -Compose $compose -Services $services -ExpectedImage $approved
    foreach ($node in $services) {
        $id = Invoke-VersionDocker @compose ps -q $node
        $state = Invoke-VersionDocker inspect --format '{{.Image}} {{.State.Health.Status}}' $id
        if ($state -cne "$approved healthy") { throw "The approved backend failed on $node." }
    }
    'Retagged containers stayed unstarted; only the three approved containers ran their entrypoints.'
} finally {
    try {
        Invoke-VersionDocker @compose down --volumes --timeout 0
        if ($tagCreated) { Invoke-VersionDocker image rm --no-prune $tag }
    } finally { Remove-Item -LiteralPath $manifest }
}
