[CmdletBinding(SupportsShouldProcess)]
param(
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
if (-not $Permissions) { $Permissions = '*:*:*' }
foreach ($setting in @{ Username=$Username; PasswordHash=$PasswordHash; MerchantScopes=$MerchantScopes;
        ChangeTicket=$ChangeTicket; Actor=$Actor; DatabaseHost=$DatabaseHost; DatabaseName=$DatabaseName;
        DatabaseUser=$DatabaseUser; MYSQL_PWD=$env:MYSQL_PWD }.GetEnumerator()) {
    if ([string]::IsNullOrWhiteSpace([string]$setting.Value)) { throw "Required setting '$($setting.Key)' is missing." }
}
if ($Username -notmatch '^[A-Za-z0-9._@-]{3,64}$') { throw 'Invalid Username.' }
if ($RoleKey -notmatch '^[A-Za-z0-9._-]{3,100}$') { throw 'Invalid RoleKey.' }
if ($ChangeTicket -notmatch '^[A-Za-z0-9._:/-]{3,100}$' -or $Actor -notmatch '^[A-Za-z0-9._@:/-]{3,100}$') {
    throw 'ChangeTicket or Actor contains unsupported characters.'
}
if ($PasswordHash -notmatch '^\$2[aby]\$\d{2}\$[./A-Za-z0-9]{53}$') {
    throw 'PasswordHash must be a BCrypt hash; plaintext passwords are not accepted.'
}
$merchants = @($MerchantScopes.Split(',') | ForEach-Object { $_.Trim() } | Where-Object { $_ })
$permissionList = @($Permissions.Split(',') | ForEach-Object { $_.Trim() } | Where-Object { $_ })
if ($merchants.Count -eq 0 -or $merchants.Where({ $_ -notmatch '^[A-Za-z0-9._-]{1,64}$' }).Count -gt 0) { throw 'Invalid merchant scope list.' }
if ($permissionList.Count -eq 0 -or $permissionList.Where({ $_ -notmatch '^[A-Za-z0-9*:_-]{1,128}$' }).Count -gt 0) { throw 'Invalid permission list.' }

$merchantValues = ($merchants | ForEach-Object { "(@user_id,'$_')" }) -join ','
$permissionValues = ($permissionList | ForEach-Object { "(@role_id,'$_')" }) -join ','
$merchantJson = ($merchants | ConvertTo-Json -Compress -AsArray).Replace("'", "''")
$permissionJson = ($permissionList | ConvertTo-Json -Compress -AsArray).Replace("'", "''")
$sql = @"
START TRANSACTION;
INSERT INTO sys_user(user_name,password,status,del_flag) VALUES ('$Username','$PasswordHash','0','0')
  ON DUPLICATE KEY UPDATE user_name=VALUES(user_name);
SELECT user_id INTO @user_id FROM sys_user WHERE user_name='$Username' FOR UPDATE;
INSERT INTO sys_role(role_key,role_name,status,del_flag) VALUES ('$RoleKey','AWS file center administrator','0','0')
  ON DUPLICATE KEY UPDATE role_name=VALUES(role_name),status='0',del_flag='0';
SELECT role_id INTO @role_id FROM sys_role WHERE role_key='$RoleKey' FOR UPDATE;
INSERT IGNORE INTO sys_user_role(user_id,role_id) VALUES (@user_id,@role_id);
INSERT IGNORE INTO sys_role_permission(role_id,permission) VALUES $permissionValues;
INSERT IGNORE INTO sys_user_merchant_scope(user_id,merchant_no) VALUES $merchantValues;
INSERT INTO sys_access_provision_audit(change_ticket,actor,target_user,target_role,merchant_scopes,permissions,action)
VALUES ('$ChangeTicket','$Actor','$Username','$RoleKey',CAST('$merchantJson' AS JSON),CAST('$permissionJson' AS JSON),'INITIAL_PROVISION');
COMMIT;
SELECT @user_id AS user_id,@role_id AS role_id;
"@

if ($PSCmdlet.ShouldProcess("$DatabaseHost/$DatabaseName", "Provision scoped production administrator for ticket $ChangeTicket")) {
    $sql | mysql --host=$DatabaseHost --port=$DatabasePort --user=$DatabaseUser --database=$DatabaseName --batch --skip-column-names
    if ($LASTEXITCODE -ne 0) { throw "MySQL provisioning failed with exit code $LASTEXITCODE." }
    Write-Output "Provisioning committed for ticket $ChangeTicket; no secret material was logged."
}
