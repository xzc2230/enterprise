[CmdletBinding()]
param(
    [string]$BindAddress = $(if ($env:NGINX_BIND_ADDRESS) { $env:NGINX_BIND_ADDRESS } else { '127.0.0.1' }),
    [string]$PublicTlsTerminated = $env:PUBLIC_TLS_TERMINATED
)

$ErrorActionPreference = 'Stop'
$private = $BindAddress -in '127.0.0.1','::1','localhost'
if (-not $private -and $PublicTlsTerminated -ne 'true') {
    throw 'A non-loopback NGINX_BIND_ADDRESS requires PUBLIC_TLS_TERMINATED=true and a reviewed external TLS terminator.'
}
if ($env:APP_AUTH_BOOTSTRAP_ENABLED -eq 'true') { throw 'Production must keep APP_AUTH_BOOTSTRAP_ENABLED=false.' }
Write-Output $(if ($private) { 'PASS: Nginx plaintext listener is loopback-only.' } else { 'PASS: external TLS termination was explicitly attested.' })
