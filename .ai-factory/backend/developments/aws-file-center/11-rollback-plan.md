# AWS File Center rollback plan

## Before deployment

1. Snapshot the application database and record binary-log coordinates; verify a restore into an isolated instance.
2. Record row counts for `tb_version_config`, release/file/project tables, and Flyway history.
3. Preserve the previous backend/frontend images and Nginx configuration by immutable digest.
4. Confirm the existing `/api/v1/version` response using a canary merchant.

## Application rollback

1. Stop new AWS administration writes and multipart initiation at the edge.
2. Drain the new backend instances, then route traffic to the previous immutable images and previous Nginx configuration.
3. Keep `/api/v1/version` online; `tb_version_config` is never deleted or rewritten by rollback.
4. Abort only upload sessions created by this release after checking their durable task and S3 version receipts. Do not bulk-delete object prefixes.
5. Restore Redis version-cache credentials/configuration through the existing cutover procedure, then warm and probe the compatibility endpoint.

## Data rollback

Flyway migrations are forward-only in production. Prefer application rollback while retaining additive tables. If database restore is required, stop all writers, restore the verified snapshot to a new instance, replay only reviewed pre-cutover binlog ranges, compare counts/checksums, and switch the datasource. Never manually drop release/file tables or mutate legacy version rows in place.

## Verification and escalation

Verify login, old version API, published download, merchant isolation, billing read, and reconciliation queues. Capture orphaned S3 versions for manual review. Escalate any ambiguous upload/publication receipt rather than deleting it. Production restore duration and operator rehearsal remain pending on the production-like copy.
