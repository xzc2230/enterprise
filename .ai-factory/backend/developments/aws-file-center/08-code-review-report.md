# AWS File Center code review report

Status: implementation self-review complete; independent reviewer approval pending.

Reviewed boundaries include `/api/aws/**` authentication and merchant scope, immutable S3 object addressing, multipart state transitions, release compatibility, usage/billing, recycle protection, LocalStack-only endpoint exceptions, Nginx routing, and production Compose isolation.

Findings resolved during release verification:

- Development host ports are overrideable while preserving existing defaults.
- Compose no longer pre-creates application tables behind Flyway's history; Flyway is the single schema owner.
- Custom STS routing uses the same prevalidated endpoint and guarded HTTP transport as the explicitly approved local S3 endpoint. Local endpoint exceptions still require exactly one `local` or `test` profile and are not enabled in production.
- Production explicitly clears the custom endpoint and disables path-style addressing.
- Browser object bytes never traverse Nginx; upload initiation is limited to 64 KiB and other administrative API requests to 2 MiB.
- Multipart unload now clears the paused state before releasing waiters, preventing an orphaned promise.

No approval or human signature is recorded in this document.
