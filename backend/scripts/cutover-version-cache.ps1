# Run on the production Compose host with its existing .env and a fresh REDIS_PASSWORD_V2.
$ErrorActionPreference = 'Stop'
$composeFile = (Resolve-Path (Join-Path $PSScriptRoot '../../docker-compose.prod.yml')).Path

function Invoke-VersionCompose {
    & docker compose -f $composeFile @args
    if ($LASTEXITCODE -ne 0) { throw "Version cache cutover stopped at docker compose $($args[0])." }
}

Invoke-VersionCompose config --quiet
Invoke-VersionCompose build backend-1 backend-2 backend-3
Invoke-VersionCompose stop nginx
Invoke-VersionCompose stop backend-1 backend-2 backend-3
Invoke-VersionCompose up -d --no-deps --force-recreate --wait redis
Invoke-VersionCompose up -d --no-build --wait backend-1 backend-2 backend-3 nginx
