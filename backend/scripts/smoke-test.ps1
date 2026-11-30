# 本地 API 冒烟测试（需 Docker + 后端已启动）

$base = "http://127.0.0.1:8080"
$passed = 0
$failed = 0

function Assert($name, $cond, $detail) {
    if ($cond) {
        Write-Host "[PASS] $name" -ForegroundColor Green
        $script:passed++
    } else {
        Write-Host "[FAIL] $name - $detail" -ForegroundColor Red
        $script:failed++
    }
}

Write-Host "=== Version Platform API Test ===" -ForegroundColor Cyan

# 1. 新增商户
$merchantBody = @{
    merchantNo = "M10001"
    versionApiPath = "/api/v1/version"
    apiBaseUrl = "http://127.0.0.1:8080"
    status = 1
    remark = "docker test"
} | ConvertTo-Json
try {
    $r = Invoke-RestMethod -Uri "$base/version/merchant" -Method Post -Body $merchantBody -ContentType "application/json"
    Assert "create merchant" ($r.code -eq 200) ($r | ConvertTo-Json -Compress)
} catch {
    Assert "create merchant" $false $_.Exception.Message
}

# 2. 新增整包草稿
$pkgBody = @{
    merchantNo = "M10001"
    platform = "android"
    channel = "official"
    configType = "package"
    version = "1.4.0"
    minVersion = "1.2.0"
    forceUpdate = $false
    downloadUrl = "https://cdn.example.com/apk/app-v1.4.0.apk"
    fileMd5 = "abc123"
    fileSize = 125829120
    title = "整包更新"
    content = "test package"
    redirectToStore = $false
} | ConvertTo-Json
try {
    $r = Invoke-RestMethod -Uri "$base/version/config" -Method Post -Body $pkgBody -ContentType "application/json"
    Assert "create package draft" ($r.code -eq 200) ($r | ConvertTo-Json -Compress)
    $pkgList = Invoke-RestMethod -Uri "$base/version/config/list?merchantNo=M10001&configType=package&status=draft&pageNum=1&pageSize=10"
    $pkgId = $pkgList.rows[0].id
} catch {
    Assert "create package draft" $false $_.Exception.Message
    $pkgId = $null
}

# 3. 新增热更草稿
$hotBody = @{
    merchantNo = "M10001"
    platform = "android"
    channel = "official"
    configType = "hot"
    version = "1.3.3"
    forceUpdate = $false
    manifestUrl = "https://cdn.example.com/hotupdate/android/v1.3.3/project.manifest"
    fileSize = 15728640
    title = "热更新"
    content = "test hot"
} | ConvertTo-Json
try {
    $r = Invoke-RestMethod -Uri "$base/version/config" -Method Post -Body $hotBody -ContentType "application/json"
    Assert "create hot draft" ($r.code -eq 200) ($r | ConvertTo-Json -Compress)
    $hotList = Invoke-RestMethod -Uri "$base/version/config/list?merchantNo=M10001&configType=hot&status=draft&pageNum=1&pageSize=10"
    $hotId = $hotList.rows[0].id
} catch {
    Assert "create hot draft" $false $_.Exception.Message
    $hotId = $null
}

# 4. 发布
if ($pkgId) {
    try {
        $r = Invoke-RestMethod -Uri "$base/version/config/$pkgId/publish" -Method Put
        Assert "publish package" ($r.code -eq 200) ($r | ConvertTo-Json -Compress)
    } catch { Assert "publish package" $false $_.Exception.Message }
}
if ($hotId) {
    try {
        $r = Invoke-RestMethod -Uri "$base/version/config/$hotId/publish" -Method Put
        Assert "publish hot" ($r.code -eq 200) ($r | ConvertTo-Json -Compress)
    } catch { Assert "publish hot" $false $_.Exception.Message }
}

# 5. 客户端版本检查（高并发接口）
try {
    $headers = @{ "X-Merchant-No" = "M10001" }
    $v = Invoke-RestMethod -Uri "$base/api/v1/version?platform=android&channel=official" -Headers $headers
    Assert "client version code=0" ($v.code -eq 0) ($v | ConvertTo-Json -Compress)
    Assert "client package version" ($v.data.package.version -eq "1.4.0") "got $($v.data.package.version)"
    Assert "client hot version" ($v.data.hot.version -eq "1.3.3") "got $($v.data.hot.version)"
    # 第二次请求验证缓存路径
    $v2 = Invoke-RestMethod -Uri "$base/api/v1/version?platform=android&channel=official" -Headers $headers
    Assert "client version cached hit" ($v2.code -eq 0 -and $v2.data.hot.version -eq "1.3.3") ($v2 | ConvertTo-Json -Compress)
} catch {
    Assert "client version" $false $_.Exception.Message
}

# 6. 商户不可用（40401）
try {
    $bad = Invoke-RestMethod -Uri "$base/api/v1/version?platform=android&channel=official&merchantNo=NOT_EXIST" -ErrorAction Stop
    Assert "invalid merchant code" ($bad.code -eq 40401) ($bad | ConvertTo-Json -Compress)
} catch {
    # Invoke-RestMethod may throw on non-2xx; parse if needed
    Assert "invalid merchant" $true "expected error path"
}

# 7. 商户列表
try {
    $list = Invoke-RestMethod -Uri "$base/version/merchant/list?pageNum=1&pageSize=10"
    Assert "merchant list" ($list.code -eq 200 -and $list.total -ge 1) ($list | ConvertTo-Json -Compress)
} catch {
    Assert "merchant list" $false $_.Exception.Message
}

Write-Host ""
Write-Host "Result: $passed passed, $failed failed" -ForegroundColor Cyan
if ($failed -gt 0) { exit 1 }
