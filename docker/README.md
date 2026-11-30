# 本地 Docker 说明见 docker/README.md
# 生产部署与 1 万 QPS 容量规划见 docker/DEPLOYMENT.md

```bash
docker compose up -d
docker compose ps
```

| 服务 | 端口 | 账号 |
|---|---|---|
| MySQL 8 | 3306 | root / root123，库 `version_platform` |
| Redis 7 | 6379 | 无密码 |

## 停止

```bash
docker compose down
```

保留数据卷：`docker compose down`（不加 `-v`）

清空数据：`docker compose down -v`
