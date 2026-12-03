export function storageVerificationState(row:{lastTestResult?:string|null;cleanupPending?:boolean}) {
  if(row.cleanupPending)return {label:'待清理探针',description:'只读检查不会清理历史探针。项目保存或凭证轮换前，需完成清理和至少 3 分钟的安全核对窗口。'}
  switch(row.lastTestResult) {
    case 'REACHABLE_READ_ONLY':return {label:'只读验证成功',description:'桶访问、AWS 身份、版本目录读取已通过。不会自动升级为完整验证；保存项目会校验存储能力，文件仍须实际上传至可用后下载核对。'}
    case 'CAPABILITY_VERIFIED':return {label:'存储能力验证成功',description:'项目绑定或凭证轮换的存储探针已通过。文件仍须完成实际上传、服务端完整性校验和下载验证。'}
    case 'CLEANUP_SUCCEEDED':return {label:'历史探针清理完成',description:'可以使用相同项目参数重新保存，继续存储能力验证。'}
    case 'FORBIDDEN':return {label:'AWS 拒绝访问',description:'请点击测试配置查看具体失败操作和对应权限。'}
    case 'INVALID_CREDENTIALS':return {label:'凭证无效',description:'请核对成对的 Access Key / Secret Key。'}
    case 'TIMEOUT':case 'NETWORK_ERROR':case 'DNS_ERROR':return {label:'连接异常',description:'请点击测试配置查看网络检查结果。'}
    default:return {label:row.lastTestResult||'尚未验证',description:'测试配置只检查只读连接；完整上传需要文件状态为可用，并实际下载核对。'}
  }
}
