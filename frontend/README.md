# Version Admin UI

Vue3 + Vite + Element Plus 管理后台。

## 启动

```bash
cd frontend
npm install
npm run dev
```

访问 http://localhost:5173 ，API 通过 Vite 代理到 `http://127.0.0.1:8080`。

## AWS 上传

版本配置表单内可上传整包 / Manifest 到 S3，需后端开启 `aws.s3.enabled=true` 并配置密钥（见 `backend/README.md`）。
