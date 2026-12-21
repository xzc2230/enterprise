# 上传 SHA-256 的 CSP / WebAssembly 兼容修复

## 原因与改动

上传组件使用 `hash-wasm` 在初始化上传接口前分块计算完整文件 SHA-256。原生产 Nginx 策略的 `script-src 'self'` 阻止 WebAssembly 编译，与 AWS IAM 权限无关。

`docker/nginx/nginx.conf` 仅将该指令改为 `script-src 'self' 'wasm-unsafe-eval'`。没有添加 JavaScript 的 `'unsafe-eval'`、内联脚本授权，也没有改变 default-src、base-uri、object-src、frame-ancestors、style-src、img-src、connect-src 或可信入口规则。

部署时使用更新后的 Nginx 模板生成配置并检查、重载。若 CDN 或上游网关还返回另一条 CSP，也须检查最终响应中的全部策略；多条 CSP 会同时约束页面，不能靠额外添加一条宽松策略解除已有策略的限制。

## 回归检查

- `VersionRedisCutoverTest`：先验证旧配置因缺少 `wasm-unsafe-eval` 失败，再验证修改后的 CSP 和原有生产入口安全配置共 2 项通过。脚本来源精确限定为 `'self'` 与 `'wasm-unsafe-eval'`，保留其他安全指令及经过审核的上传来源。
- `uploadHash.spec.ts`：使用真实 `hash-wasm`，验证空文件及超过 8 MiB 数据按 4 MiB 分块计算的结果，与独立生成的 SHA-256 测试向量一致。
- 与现有 `MultipartUploader.spec.ts` 一起执行，共 21 项前端测试通过；上传组件原有的模拟测试不替代真实 WASM 初始化测试。
- 前端 `npm run build` 通过（包含 TypeScript 检查和 Vite 生产构建）。
- 临时本机 Nginx 的 `nginx -t` 通过，实际 HTTP 响应含 `script-src 'self' 'wasm-unsafe-eval'`，没有 JavaScript `'unsafe-eval'`，其余安全指令保留。

## test02 真实 S3 验证

日期：2026-12-18（Asia/Shanghai）。使用现有本地管理员和 test02 已保存的配置 3，没有修改 AWS 权限或凭证。

- 项目 / 目录：projectId 2 / folderId 5。
- 桶：`hx-towin-test`，区域 `ap-southeast-1`。
- 文件：`csp-wasm-package-20261218-172910.zip`，9,437,336 字节。
- SHA-256：`a224e848cd7f9ef65b283274e1fa431d25908dec6b12101312c05b56577ea922`。
- 旧接口 `/version/upload/initiate` → 分片签名 → 真实 S3 PUT → `/complete` → 文件详情轮询。
- S3 OPTIONS 允许 `http://127.0.0.1:5173` 的 PUT；PUT 返回 HTTP 200 和 ETag，且向浏览器暴露 ETag。
- fileId **57**，最终状态 **AVAILABLE**，后台校验方式 **STREAM_SHA256**，校验字节数与文件大小相等。
- 上传及后台校验链路约 58 秒；独立下载复核的文件字节数和 SHA-256 均与原包一致。

下载测试最初错误地把后台 Authorization 头加到了 S3 预签名 URL 上，收到 400；按页面的下载方式移除该多余请求头后，复核通过。这是测试脚本问题，未修改应用下载逻辑。

## 验证边界

本次真实上传通过旧接口及 S3 HTTP 请求完成。浏览器自动化连接连续超时，未完成浏览器页面选包上传及浏览器内 CSP 执行验证。真实 WASM 库测试、Nginx 实际响应头检查与真实 S3 上传下载已分别完成，不能将它们表述为已完成浏览器端到端测试。

本次未部署到远程生产环境，未推送 Git。测试文件保留为可用状态，便于在 test02 文件列表核对。
