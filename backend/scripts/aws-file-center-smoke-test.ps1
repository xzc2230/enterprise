[CmdletBinding()]
param(
    [string]$BaseUrl = 'http://localhost:8080',
    [string]$Username = 'admin',
    [string]$Password = $env:AWS_FILE_CENTER_SMOKE_PASSWORD,
    [string]$MerchantNo = 'smoke-merchant',
    [string]$Bucket = $env:AWS_S3_BUCKET,
    [string]$Region = $env:AWS_REGION,
    [AllowEmptyString()][string]$StorageEndpoint = $env:AWS_S3_ENDPOINT,
    [AllowEmptyString()][string]$BrowserStorageEndpoint = $env:AWS_FILE_CENTER_SMOKE_BROWSER_ENDPOINT,
    [string]$PathStyleAccess = $env:AWS_S3_PATH_STYLE_ACCESS,
    [string]$AccessKey = $env:AWS_ACCESS_KEY_ID,
    [string]$SecretKey = $env:AWS_SECRET_ACCESS_KEY,
    [switch]$ProvisionLocalScope,
    [int]$BillingWaitSeconds = 150
)

$ErrorActionPreference = 'Stop'
$script:Token = $null
$script:Run = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds().ToString()

foreach ($required in @{ Password=$Password; Bucket=$Bucket; Region=$Region; AccessKey=$AccessKey; SecretKey=$SecretKey }.GetEnumerator()) {
    if ([string]::IsNullOrWhiteSpace([string]$required.Value)) {
        throw "Set -$($required.Key) or its documented environment variable before running the smoke test."
    }
}
if ($PathStyleAccess -notin 'true','false') { throw 'PathStyleAccess must be explicitly true or false.' }
$pathStyle = [bool]::Parse($PathStyleAccess)

function New-Key([string]$name) { "smoke-$name-$($script:Run)-$([guid]::NewGuid())" }

function Invoke-Api {
    param([string]$Method, [string]$Path, $Body, [hashtable]$Headers = @{})
    $all = @{} + $Headers
    if ($script:Token) { $all.Authorization = "Bearer $($script:Token)" }
    $args = @{ Method = $Method; Uri = "$BaseUrl$Path"; Headers = $all; ContentType = 'application/json' }
    if ($null -ne $Body) { $args.Body = ($Body | ConvertTo-Json -Depth 12 -Compress) }
    return Invoke-RestMethod @args
}

function Assert-That([bool]$condition, [string]$message) {
    if (-not $condition) { throw "Smoke assertion failed: $message" }
}

function Get-StatusCode([scriptblock]$action) {
    try { & $action; return 200 }
    catch {
        if ($_.Exception.Response -and $_.Exception.Response.StatusCode) {
            return [int]$_.Exception.Response.StatusCode
        }
        throw
    }
}

function Invoke-SignedStorageRequest([string]$Method, [string]$Url, $Body = $null) {
    $signed = [uri]$Url
    $request = @{ Method = $Method; Uri = $signed }
    if (-not [string]::IsNullOrWhiteSpace($BrowserStorageEndpoint)) {
        $browser = [uri]$BrowserStorageEndpoint
        $request.Uri = [uri]::new($browser, $signed.PathAndQuery)
        $request.Headers = @{ Host = $signed.Authority }
    }
    if ($null -ne $Body) { $request.Body = $Body }
    return Invoke-WebRequest @request
}

Write-Host '[1/13] Login'
$login = Invoke-Api POST '/api/aws/auth/login' @{ username = $Username; password = $Password }
$script:Token = $login.data.accessToken
Assert-That ($script:Token.Length -gt 20) 'login did not return a bearer token'

if ($ProvisionLocalScope) {
    Write-Host '[2/13] Provision local-only merchant scope'
    $escapedMerchant = $MerchantNo.Replace("'", "''")
    $sql = "INSERT IGNORE INTO tb_version_merchant(merchant_no,version_api_path,status,remark,create_by,update_by) VALUES('$escapedMerchant','/api/v1/version',1,'local smoke test','smoke','smoke'); INSERT IGNORE INTO sys_user_merchant_scope(user_id,merchant_no) SELECT user_id,'$escapedMerchant' FROM sys_user WHERE user_name='admin';"
    if ([string]::IsNullOrWhiteSpace($env:MYSQL_ROOT_PASSWORD)) { throw 'ProvisionLocalScope requires MYSQL_ROOT_PASSWORD in the environment.' }
    $database = if ($env:MYSQL_DATABASE) { $env:MYSQL_DATABASE } else { 'version_platform' }
    docker compose exec -T -e MYSQL_PWD mysql mysql -uroot $database -e $sql | Out-Null
} else {
    Write-Host '[2/13] Use pre-provisioned merchant scope'
}

Write-Host '[3/13] Create and probe storage configuration'
$storageRequest = @{
    name = "Smoke AWS $($script:Run)"; provider = 'AWS_S3'; region = $Region
    bucket = $Bucket; pathStyleAccess = $pathStyle; status = 'ENABLED'
    accessKey = $AccessKey; secretKey = $SecretKey
}
if (-not [string]::IsNullOrWhiteSpace($StorageEndpoint)) { $storageRequest.endpoint = $StorageEndpoint }
$storage = (Invoke-Api POST '/api/aws/storage-configs' $storageRequest).data
$probe = (Invoke-Api POST "/api/aws/storage-configs/$($storage.id)/test" $null).data
Assert-That ($probe.success -eq $true) 'storage capability probe did not succeed'

Write-Host '[4/13] Create project and nested folders'
$projectRequest = @{
    merchantNo = $MerchantNo; projectCode = "smoke-$($script:Run)"; projectName = "Smoke $($script:Run)"
    storageConfigId = $storage.id; currency = 'USD'; status = 'ENABLED'
}
$project = $null
$verificationDeadline = [DateTimeOffset]::UtcNow.AddMinutes(4)
do {
    try { $project = (Invoke-Api POST '/api/aws/projects' $projectRequest).data }
    catch {
        $status = if ($_.Exception.Response) { [int]$_.Exception.Response.StatusCode } else { 0 }
        if ($status -ne 409 -or [DateTimeOffset]::UtcNow -ge $verificationDeadline) { throw }
        Write-Host '  capability cleanup reconciliation pending; retrying the same project request in 10s'
        Start-Sleep -Seconds 10
    }
} while (-not $project)
$folder1 = (Invoke-Api POST '/api/aws/folders' @{ projectId = $project.id; parentId = $project.rootFolderId; folderName = 'packages' }).data
$folder2 = (Invoke-Api POST '/api/aws/folders' @{ projectId = $project.id; parentId = $folder1.id; folderName = 'stable' }).data

Write-Host '[5/13] Multipart upload fixture directly to S3'
$fixture = [Text.Encoding]::UTF8.GetBytes("aws-file-center-smoke-$($script:Run)`n")
$sha = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($fixture)).ToLowerInvariant()
$upload = (Invoke-Api POST '/api/aws/uploads/initiate' @{
    projectId = $project.id; folderId = $folder2.id; displayName = 'smoke-package.zip'
    contentType = 'application/zip'; sizeBytes = $fixture.Length; sha256 = $sha
} @{ 'Idempotency-Key' = (New-Key 'init') }).data
$signed = (Invoke-Api POST "/api/aws/uploads/$($upload.uploadId)/parts/sign" @{ partNumber = 1; results = @() }).data
$put = Invoke-SignedStorageRequest PUT $signed.url $fixture
$etag = $put.Headers.ETag
Assert-That (-not [string]::IsNullOrWhiteSpace($etag)) 'S3 PUT did not return ETag'
$file = (Invoke-Api POST "/api/aws/uploads/$($upload.uploadId)/complete" @{
    sha256 = $sha; parts = @(@{ partNumber = 1; etag = $etag });
    results = @(@{ attemptId = $signed.attemptId; partNumber = 1; outcome = 'SUCCEEDED' })
} @{ 'Idempotency-Key' = (New-Key 'complete') }).data
for ($i = 0; $file.status -eq 'UPLOADING' -and $i -lt 20; $i++) {
    Start-Sleep -Seconds 3
    $file = (Invoke-Api GET "/api/aws/files/$($upload.fileId)" $null).data
}
Assert-That ($file.status -eq 'AVAILABLE') 'provider checksum confirmation did not reach AVAILABLE'

Write-Host '[6/13] Create and publish release'
$release = (Invoke-Api POST '/api/aws/releases' @{
    projectId = $project.id; platform = 'windows'; channel = 'stable'; releaseType = 'package'
    version = "1.0.$($script:Run)"; minVersion = '1.0.0'; forceUpdate = $false; redirectToStore = $false
    title = 'Smoke release'; content = 'Automated smoke release'
    files = @(@{ fileId = $file.id; fileRole = 'PACKAGE'; sortOrder = 1; requiredFlag = $true })
}).data
$published = (Invoke-Api POST "/api/aws/releases/$($release.id)/publish" $null).data
Assert-That ($published.status -eq 'PUBLISHED') 'release did not publish'

Write-Host '[7/13] Call compatibility version API'
$legacy = Invoke-Api GET "/api/v1/version?merchantNo=$([uri]::EscapeDataString($MerchantNo))&platform=windows&channel=stable" $null
Assert-That ($legacy.code -eq 0) 'legacy version endpoint did not resolve the published release'

Write-Host '[8/13] Follow metered download redirect'
$detail = (Invoke-Api GET "/api/aws/files/$($file.id)" $null).data
Assert-That (-not [string]::IsNullOrWhiteSpace($detail.downloadUrl)) 'download token was not returned'
$downloadUri = if ($detail.downloadUrl.StartsWith('http')) { $detail.downloadUrl } else { "$BaseUrl$($detail.downloadUrl)" }
$redirect = Invoke-WebRequest -Uri $downloadUri -Headers @{ Authorization = "Bearer $($script:Token)" } -MaximumRedirection 0 -SkipHttpErrorCheck
Assert-That ($redirect.StatusCode -in 302, 303, 307, 308) 'download gateway did not redirect'
$download = Invoke-SignedStorageRequest GET $redirect.Headers.Location
Assert-That ($download.RawContentLength -eq $fixture.Length) 'redirected download length differs from fixture'

Write-Host '[9/13] Verify published-file delete protection'
$protected = Get-StatusCode { Invoke-Api DELETE "/api/aws/files/$($file.id)" $null @{ 'Idempotency-Key' = (New-Key 'protected') } }
Assert-That ($protected -eq 409) 'published file was not protected from recycle'

Write-Host '[10/13] Install price rules and advance local billing cursor'
$today = [DateTime]::UtcNow.ToString('yyyy-MM-dd')
$existingRules = (Invoke-Api GET "/api/aws/price-rules?region=$([uri]::EscapeDataString($Region))&currency=USD&page=1&pageSize=200" $null).data.items
foreach ($item in 'STORAGE_GB_DAY','UPLOAD_REQUEST','DOWNLOAD_REQUEST','DOWNLOAD_GB') {
    if (-not ($existingRules | Where-Object item -eq $item)) {
        Invoke-Api POST '/api/aws/price-rules' @{
            region = $Region; item = $item; currency = 'USD'; effectiveFrom = $today
            unitSize = '1'; unitPrice = $(if ($item -like '*GB*') { '0.01' } else { '0.001' })
        } | Out-Null
    }
}
if ($ProvisionLocalScope) {
    $yesterday = [DateTime]::UtcNow.AddDays(-1).ToString('yyyy-MM-dd')
    $sql = "UPDATE tb_storage_project SET meter_next_day='$yesterday' WHERE id=$($project.id);"
    docker compose exec -T -e MYSQL_PWD mysql mysql -uroot $database -e $sql | Out-Null
}

Write-Host '[11/13] Wait for usage aggregation and estimated bill'
$deadline = [DateTimeOffset]::UtcNow.AddSeconds($BillingWaitSeconds)
$bill = $null
do {
    $page = (Invoke-Api GET "/api/aws/bills?projectId=$($project.id)&page=1&pageSize=20" $null).data
    $bill = $page.items | Select-Object -First 1
    if (-not $bill) { Start-Sleep -Seconds 5 }
} while (-not $bill -and [DateTimeOffset]::UtcNow -lt $deadline)
Assert-That ($null -ne $bill) 'scheduled usage aggregation did not produce a bill before timeout'
$recalculated = (Invoke-Api POST '/api/aws/bills/recalculate' @{ billId = $bill.id } @{ 'Idempotency-Key' = (New-Key 'bill') }).data
Assert-That ($recalculated.estimate -eq $true) 'bill is not marked as an estimate'

Write-Host '[12/13] Offline, recycle, and restore'
$offline = (Invoke-Api POST "/api/aws/releases/$($release.id)/offline" $null).data
Assert-That ($offline.status -eq 'OFFLINE') 'release did not go offline'
Invoke-Api DELETE "/api/aws/files/$($file.id)" $null @{ 'Idempotency-Key' = (New-Key 'recycle') } | Out-Null
$bin = (Invoke-Api GET "/api/aws/recycle-bin?projectId=$($project.id)&page=1&pageSize=200" $null).data.items
$entry = $bin | Where-Object { $_.kind -eq 'FILE' -and $_.id -eq $file.id } | Select-Object -First 1
Assert-That ($null -ne $entry) 'recycled file is absent from recycle bin'
$restored = (Invoke-Api POST "/api/aws/files/$($file.id)/restore" @{
    recycleBatchId = $entry.recycleBatchId; targetFolderId = $folder2.id; displayName = 'smoke-package.zip'
}).data
Assert-That ($restored.status -eq 'AVAILABLE') 'file did not restore'

Write-Host '[13/13] Smoke test passed'
[pscustomobject]@{
    projectId = $project.id; storageConfigId = $storage.id; fileId = $file.id
    releaseId = $release.id; billId = $bill.id; run = $script:Run
} | ConvertTo-Json
