# Production access and ingress runbook

This runbook is a release prerequisite. It does not add an HTTP bootstrap endpoint and it does not make the local bootstrap available in production.

## Ingress and browser controls

The production Compose file publishes Nginx plaintext HTTP on `127.0.0.1:80` by default. It does **not** contain a certificate or provide built-in TLS. Public traffic must terminate TLS at a reviewed load balancer or reverse proxy, which forwards only to the private listener. Before deployment run:

```powershell
backend/scripts/verify-production-ingress.ps1
```

For a deliberately non-loopback bind, the change record must attest the external TLS control by setting `PUBLIC_TLS_TERMINATED=true`; the preflight otherwise fails. Set `AWS_FILE_CENTER_TRUSTED_PROXY_CIDR` to the smallest reviewed CIDR of that TLS terminator. Nginx trusts `X-Forwarded-For` only from this CIDR, rejects other socket peers, derives both the login limit key and the application `X-Forwarded-For` from the validated client address, and therefore keeps clients behind one proxy in separate limits. The terminator must overwrite, not append to, inbound client forwarding headers. Confirm the public URL redirects HTTP to HTTPS, presents the approved certificate chain, and cannot reach port 80 directly. Keep `APP_AUTH_BOOTSTRAP_ENABLED=false`.

Nginx applies per-source login rate limiting and small login bodies. The application additionally applies Redis-backed IP and normalized-username limits before BCrypt, plus non-blocking exponential failure cooldown, `429 Retry-After`, and security audit events containing only hashed identifiers. Redis failure fails the login closed. Browser responses set `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, and a CSP with `frame-ancestors 'none'`.

Set `AWS_FILE_CENTER_CSP_CONNECT_SRC` to the whitespace-separated exact HTTPS origins that receive presigned browser uploads, for example `https://bucket.s3.ap-southeast-1.amazonaws.com`. Paths, queries, credentials, duplicates and wildcards are rejected. Exact AWS commercial, China, GovCloud/C2S and SC2S partition endpoints pass classification. Every exact non-AWS endpoint requires a recorded security review and `AWS_FILE_CENTER_CSP_CUSTOM_ORIGINS_APPROVED=true`. Do not place `'self'` in this variable; the template supplies it. Run the preflight before Compose so the generated browser policy cannot silently block S3 PUTs or open arbitrary connections. `style-src` alone includes `'unsafe-inline'` because Vue/Element Plus applies runtime `element.style` values for layout, dialogs and progress; `script-src` remains self-only and `connect-src` remains the exact generated allowlist. CORS is disabled by default; set `APP_SECURITY_CORS_ALLOWED_ORIGINS` only to comma-separated exact reviewed origins. Wildcards are rejected at startup.

## Initial production administrator

Prerequisites: Flyway has applied `V1.6.0`, the MySQL client is installed on the controlled operator host, and a two-person-approved change ticket exists. Generate a BCrypt hash using the approved offline secret process; never place plaintext in a command, file, ticket, or log. Load database credentials and the hash from the secret manager into process environment variables, including `MYSQL_PWD` and `AWS_FILE_CENTER_ADMIN_PASSWORD_HASH`.

Set these non-secret inputs through the environment or named parameters: username, role key, comma-separated permissions, comma-separated merchant scopes, `CHANGE_TICKET`, `CHANGE_ACTOR`, MySQL host/port/database/user. Then preview and execute:

```powershell
backend/scripts/provision-production-admin.ps1 -WhatIf
backend/scripts/provision-production-admin.ps1
```

The default `Create` mode accepts only a BCrypt hash and uses plain inserts: both username and role key must be absent, otherwise the whole transaction fails. It grants only the declared role permissions and merchant scopes and writes one immutable `sys_access_provision_audit` row keyed by change ticket. It does not rotate an existing password; rotation requires a separate approved procedure. A duplicate ticket fails rather than silently changing evidence.

Reusing an existing identity is exceptional and must be explicit: set `AWS_FILE_CENTER_ADMIN_MODE=ReuseExact` or pass `-Mode ReuseExact`. This mode never changes a user, role, membership, permission or scope. It writes its audit row only when the active user has exactly the approved role and no other role, the role has exactly that user and no other member, permissions and merchant scopes exactly equal the approved lists, and project scope is empty. Any legacy or extra grant fails closed; use a separately reviewed remediation instead of allowing this script to remove it.

After execution, have a second operator verify the returned user/role IDs and query the user-role, permission, merchant-scope, and audit rows using the ticket. Test login over HTTPS and `/api/aws/auth/me`; verify only the approved scopes are returned. Attach redacted query counts, preflight output, TLS evidence, and the audit ID to the release record. Remove secret environment variables from the operator session.

## Real AWS smoke

`aws-file-center-smoke-test.ps1` reads the login password, bucket, region, access key, secret key, endpoint, path-style choice, and optional browser endpoint from named parameters or environment. It has no embedded credentials or region. For native AWS leave `AWS_S3_ENDPOINT` and `AWS_FILE_CENTER_SMOKE_BROWSER_ENDPOINT` empty and set `AWS_S3_PATH_STYLE_ACCESS=false`; signed URLs are then used unchanged. The browser endpoint override is only for an explicitly approved local emulator. `-ProvisionLocalScope` is local-only and additionally requires `MYSQL_ROOT_PASSWORD`; never use it for production provisioning.
