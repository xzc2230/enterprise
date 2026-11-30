# 环境规范

优先 Docker。

允许 Cursor 执行：

```bash
npm install
npm run build
mvn test
mvn package
docker compose up -d
docker compose logs
docker compose down
```

禁止覆盖真实 .env 和生产配置。
