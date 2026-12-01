[CmdletBinding()]
param(
    [string]$BindAddress = $(if ($env:NGINX_BIND_ADDRESS) { $env:NGINX_BIND_ADDRESS } else { '127.0.0.1' }),
    [string]$PublicTlsTerminated = $env:PUBLIC_TLS_TERMINATED,
    [string]$TrustedProxyCidr = $env:AWS_FILE_CENTER_TRUSTED_PROXY_CIDR,
    [string]$CspConnectSrc = $env:AWS_FILE_CENTER_CSP_CONNECT_SRC,
    [string]$CustomOriginsApproved = $env:AWS_FILE_CENTER_CSP_CUSTOM_ORIGINS_APPROVED
)

$ErrorActionPreference = 'Stop'
$private = $BindAddress -in '127.0.0.1','::1','localhost'
if (-not $private -and $PublicTlsTerminated -ne 'true') {
    throw 'A non-loopback NGINX_BIND_ADDRESS requires PUBLIC_TLS_TERMINATED=true and a reviewed external TLS terminator.'
}
if ($env:APP_AUTH_BOOTSTRAP_ENABLED -eq 'true') { throw 'Production must keep APP_AUTH_BOOTSTRAP_ENABLED=false.' }

if ([string]::IsNullOrWhiteSpace($TrustedProxyCidr) -or $TrustedProxyCidr -notmatch '^([^/]+)/([0-9]{1,3})$') {
    throw 'AWS_FILE_CENTER_TRUSTED_PROXY_CIDR must be one explicit CIDR.'
}
$proxyAddress = $null
if (-not [System.Net.IPAddress]::TryParse($Matches[1], [ref]$proxyAddress)) { throw 'Trusted proxy CIDR has an invalid network address.' }
$prefix = [int]$Matches[2]
$maximumPrefix = $(if ($proxyAddress.AddressFamily -eq [System.Net.Sockets.AddressFamily]::InterNetwork) { 32 } else { 128 })
$minimumPrefix = $(if ($maximumPrefix -eq 32) { 8 } else { 32 })
if ($prefix -lt $minimumPrefix -or $prefix -gt $maximumPrefix) { throw 'Trusted proxy CIDR prefix is invalid or overly broad.' }

$origins = @($CspConnectSrc -split '\s+' | Where-Object { $_ })
if ($origins.Count -eq 0) { throw 'AWS_FILE_CENTER_CSP_CONNECT_SRC must list at least one exact HTTPS upload origin.' }
foreach ($origin in $origins) {
    if ($origin.Contains('*')) { throw "CSP upload origin '$origin' must not contain a wildcard." }
    $uri = $null
    if (-not [System.Uri]::TryCreate($origin, [System.UriKind]::Absolute, [ref]$uri) -or
        $uri.Scheme -ne 'https' -or $uri.UserInfo -or $uri.Query -or $uri.Fragment -or $uri.AbsolutePath -ne '/') {
        throw "CSP upload origin '$origin' must be an exact HTTPS origin without credentials, path, query or fragment."
    }
    $awsPartition = $uri.Host.EndsWith('.amazonaws.com',[System.StringComparison]::OrdinalIgnoreCase) -or
        $uri.Host.EndsWith('.amazonaws.com.cn',[System.StringComparison]::OrdinalIgnoreCase) -or
        $uri.Host.EndsWith('.c2s.ic.gov',[System.StringComparison]::OrdinalIgnoreCase) -or
        $uri.Host.EndsWith('.sc2s.sgov.gov',[System.StringComparison]::OrdinalIgnoreCase)
    if (-not $awsPartition -and $CustomOriginsApproved -ne 'true') {
        throw "Custom CSP upload origin '$origin' requires AWS_FILE_CENTER_CSP_CUSTOM_ORIGINS_APPROVED=true and recorded approval."
    }
    if ($awsPartition -and -not $uri.IsDefaultPort) { throw "AWS CSP upload origin '$origin' must use the default HTTPS port." }
}
if (($origins | Select-Object -Unique).Count -ne $origins.Count) { throw 'CSP upload origins must be unique.' }
Write-Output $(if ($private) { 'PASS: Nginx plaintext listener is loopback-only.' } else { 'PASS: external TLS termination was explicitly attested.' })
Write-Output "PASS: trusted proxy CIDR and $($origins.Count) exact CSP upload origin(s) validated."
