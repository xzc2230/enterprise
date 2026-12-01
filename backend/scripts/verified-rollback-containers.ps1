function Invoke-VersionDocker {
    & docker @args
    if ($LASTEXITCODE -ne 0) { throw "Docker operation failed ($($args[0]))." }
}

function Start-VerifiedRollbackBackends([string[]]$Compose, [string[]]$Services, [string]$ExpectedImage) {
    Invoke-VersionDocker @Compose create --no-build --pull never @Services
    $containers = foreach ($node in $Services) {
        $ids = @(Invoke-VersionDocker @Compose ps --all -q $node)
        if ($ids.Count -ne 1 -or [string]::IsNullOrWhiteSpace($ids[0])) { throw "Expected one stopped container for $node." }
        $identity = Invoke-VersionDocker inspect --format '{{.Image}} {{.State.Running}}' $ids[0]
        if ($identity -cne "$ExpectedImage false") { throw "Unapproved or running rollback container for $node." }
        $ids[0]
    }
    # Images on these container IDs are immutable; starting by ID cannot resolve a moved tag.
    Invoke-VersionDocker start @containers | Out-Null
    $deadline = [DateTime]::UtcNow.AddMinutes(5)
    foreach ($id in $containers) {
        do {
            $health = Invoke-VersionDocker inspect --format '{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{end}}' $id
            if ($health -ceq 'running healthy') { break }
            if ($health -cne 'running starting' -or [DateTime]::UtcNow -ge $deadline) {
                throw "The pinned rollback container $id did not become healthy."
            }
            Start-Sleep -Seconds 2
        } while ($true)
    }
}
