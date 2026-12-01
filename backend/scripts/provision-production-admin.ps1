[CmdletBinding(SupportsShouldProcess)]
param(
    [ValidateSet('Create','ReuseExact')]
    [string]$Mode = $(if ($env:AWS_FILE_CENTER_ADMIN_MODE) { $env:AWS_FILE_CENTER_ADMIN_MODE } else { 'Create' }),
    [string]$Username = $env:AWS_FILE_CENTER_ADMIN_USERNAME,
    [string]$RoleKey = $env:AWS_FILE_CENTER_ADMIN_ROLE,
    [string]$PasswordHash = $env:AWS_FILE_CENTER_ADMIN_PASSWORD_HASH,
    [string]$MerchantScopes = $env:AWS_FILE_CENTER_ADMIN_MERCHANTS,
    [string]$Permissions = $env:AWS_FILE_CENTER_ADMIN_PERMISSIONS,
    [string]$ChangeTicket = $env:CHANGE_TICKET,
    [string]$Actor = $env:CHANGE_ACTOR,
    [string]$DatabaseHost = $env:MYSQL_HOST,
    [int]$DatabasePort = $(if ($env:MYSQL_PORT) { [int]$env:MYSQL_PORT } else { 3306 }),
    [string]$DatabaseName = $env:MYSQL_DATABASE,
    [string]$DatabaseUser = $env:MYSQL_USER
)

$ErrorActionPreference = 'Stop'
if ($env:APP_AUTH_BOOTSTRAP_ENABLED -eq 'true') { throw 'Production provisioning requires APP_AUTH_BOOTSTRAP_ENABLED=false.' }
if (-not $RoleKey) { $RoleKey = 'aws_file_center_admin' }
foreach ($setting in @{ Username=$Username; MerchantScopes=$MerchantScopes; Permissions=$Permissions;
        ChangeTicket=$ChangeTicket; Actor=$Actor; DatabaseHost=$DatabaseHost; DatabaseName=$DatabaseName;
        DatabaseUser=$DatabaseUser; MYSQL_PWD=$env:MYSQL_PWD }.GetEnumerator()) {
    if ([string]::IsNullOrWhiteSpace([string]$setting.Value)) { throw "Required setting '$($setting.Key)' is missing." }
}
if ($Username -notmatch '^[A-Za-z0-9._@-]{3,64}$') { throw 'Invalid Username.' }
if ($RoleKey -notmatch '^[A-Za-z0-9._-]{3,100}$') { throw 'Invalid RoleKey.' }
if ($ChangeTicket -notmatch '^[A-Za-z0-9._:/-]{3,100}$' -or $Actor -notmatch '^[A-Za-z0-9._@:/-]{3,100}$') {
    throw 'ChangeTicket or Actor contains unsupported characters.'
}
if ($Mode -eq 'Create' -and $PasswordHash -notmatch '^\$2[aby]\$\d{2}\$[./A-Za-z0-9]{53}$') {
    throw 'PasswordHash must be a BCrypt hash; plaintext passwords are not accepted.'
}
$merchants = @($MerchantScopes.Split(',') | ForEach-Object { $_.Trim() } | Where-Object { $_ })
$permissionList = @($Permissions.Split(',') | ForEach-Object { $_.Trim() } | Where-Object { $_ })
if ($merchants.Count -eq 0 -or $merchants.Where({ $_ -notmatch '^[A-Za-z0-9._-]{1,64}$' }).Count -gt 0) { throw 'Invalid merchant scope list.' }
if ($permissionList.Count -eq 0 -or $permissionList.Where({ $_ -notmatch '^[A-Za-z0-9*:_-]{1,128}$' }).Count -gt 0) { throw 'Invalid permission list.' }
if (($merchants | Select-Object -Unique).Count -ne $merchants.Count -or
    ($permissionList | Select-Object -Unique).Count -ne $permissionList.Count) { throw 'Approved scope and permission lists must not contain duplicates.' }

$merchantValues = ($merchants | ForEach-Object { "(@user_id,'$_')" }) -join ','
$permissionValues = ($permissionList | ForEach-Object { "(@role_id,'$_')" }) -join ','
$merchantJson = ($merchants | ConvertTo-Json -Compress -AsArray).Replace("'", "''")
$permissionJson = ($permissionList | ConvertTo-Json -Compress -AsArray).Replace("'", "''")
$createSql = @"
START TRANSACTION;
-- Plain INSERTs intentionally require both the approved user and role to be absent.
-- Any pre-existing identity fails the transaction instead of being silently elevated.
INSERT INTO sys_user(user_name,password,status,del_flag) VALUES ('$Username','$PasswordHash','0','0');
SELECT user_id INTO @user_id FROM sys_user WHERE user_name='$Username' FOR UPDATE;
INSERT INTO sys_role(role_key,role_name,status,del_flag) VALUES ('$RoleKey','AWS file center administrator','0','0');
SELECT role_id INTO @role_id FROM sys_role WHERE role_key='$RoleKey' FOR UPDATE;
INSERT INTO sys_user_role(user_id,role_id) VALUES (@user_id,@role_id);
INSERT INTO sys_role_permission(role_id,permission) VALUES $permissionValues;
INSERT INTO sys_user_merchant_scope(user_id,merchant_no) VALUES $merchantValues;
INSERT INTO sys_access_provision_audit(change_ticket,actor,target_user,target_role,merchant_scopes,permissions,action)
VALUES ('$ChangeTicket','$Actor','$Username','$RoleKey',CAST('$merchantJson' AS JSON),CAST('$permissionJson' AS JSON),'INITIAL_PROVISION');
COMMIT;
SELECT @user_id AS user_id,@role_id AS role_id;
"@

$permissionIn = ($permissionList | ForEach-Object { "'$_'" }) -join ','
$merchantIn = ($merchants | ForEach-Object { "'$_'" }) -join ','
$reuseSql = @"
START TRANSACTION;
SET @user_id=(SELECT user_id FROM sys_user WHERE user_name='$Username' AND status='0' AND del_flag='0');
SET @role_id=(SELECT role_id FROM sys_role WHERE role_key='$RoleKey' AND status='0' AND del_flag='0');
-- ReuseExact is verification-only: it neither adds membership nor changes grants.
-- The approved user/role relationship and every permission/scope set must match exactly.
INSERT INTO sys_access_provision_audit(change_ticket,actor,target_user,target_role,merchant_scopes,permissions,action)
SELECT '$ChangeTicket','$Actor','$Username','$RoleKey',CAST('$merchantJson' AS JSON),CAST('$permissionJson' AS JSON),'REUSE_VERIFIED'
WHERE @user_id IS NOT NULL AND @role_id IS NOT NULL
  AND (SELECT COUNT(*) FROM sys_user_role WHERE user_id=@user_id)=1
  AND (SELECT COUNT(*) FROM sys_user_role WHERE user_id=@user_id AND role_id=@role_id)=1
  AND (SELECT COUNT(*) FROM sys_user_role WHERE role_id=@role_id)=1
  AND (SELECT COUNT(*) FROM sys_role_permission WHERE role_id=@role_id)=$($permissionList.Count)
  AND (SELECT COUNT(*) FROM sys_role_permission WHERE role_id=@role_id AND permission IN ($permissionIn))=$($permissionList.Count)
  AND (SELECT COUNT(*) FROM sys_user_merchant_scope WHERE user_id=@user_id)=$($merchants.Count)
  AND (SELECT COUNT(*) FROM sys_user_merchant_scope WHERE user_id=@user_id AND merchant_no IN ($merchantIn))=$($merchants.Count)
  AND (SELECT COUNT(*) FROM sys_user_project_scope WHERE user_id=@user_id)=0;
SET @verified=ROW_COUNT();
COMMIT;
SELECT IF(@verified=1,'REUSE_EXACT_OK','REUSE_EXACT_MISMATCH');
"@
$sql = $(if ($Mode -eq 'Create') { $createSql } else { $reuseSql })

if ($PSCmdlet.ShouldProcess("$DatabaseHost/$DatabaseName", "Provision scoped production administrator for ticket $ChangeTicket")) {
    $result = $sql | mysql --host=$DatabaseHost --port=$DatabasePort --user=$DatabaseUser --database=$DatabaseName --batch --skip-column-names
    if ($LASTEXITCODE -ne 0) { throw "MySQL provisioning failed with exit code $LASTEXITCODE." }
    if ($Mode -eq 'ReuseExact' -and $result -notcontains 'REUSE_EXACT_OK') {
        throw 'Existing identity was not reused: Role member set is not exact; Permission set is not exact; Merchant scope set is not exact; or Project scope set is not empty.'
    }
    if ($Mode -eq 'Create') { $result | Write-Output }
    Write-Output "$Mode provisioning committed for ticket $ChangeTicket; no secret material was logged."
}
