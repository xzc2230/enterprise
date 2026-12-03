# Upload Verification Latency Implementation Plan

> Execute the approved design using subagent-driven-development with independent ownership and final review.

**Goal:** Fast independently verified small uploads and accurate observable upload progress.

**Architecture:** Preserve multipart and publication mechanisms; insert bounded exact-version stream hashing before Batch fallback. Read progress from the existing upload journal and expose optional response metadata; use that metadata in list/detail and uploader final-state polling.

**Tech stack:** Java 21, Spring Boot, AWS SDK v2, MySQL, Vue 3, Vitest, JUnit, browser UI.

## Global constraints
- Existing API paths/status contract and safety checks remain compatible.
- Small limit 8 MiB; bounded streaming; never trust client hash metadata alone.
- No keys/provider messages in progress. No schema or AWS policy changes.
- Preserve user-owned untracked diagnostic files and docs/aws.

## Tasks
- [x] Backend exact-version hashing: failing boundary/identity tests; implement streaming and service fast path; verify mismatch, recovery and large-file Batch behavior.
- [x] Progress DTO/query: failing tests; derive scoped optional progress in batched list/detail reads; persist verification timestamps/method; verify authorization and legacy records.
- [x] Frontend: failing tests; phase labels, elapsed/slow/error guidance, reliable final-state polling and unmount cleanup; verify no abort during confirmation/verification; typecheck/build.
- [x] Review spec and quality; address findings; run relevant integrated regression suite.
- [x] Apply locally preserving environment, execute test02 page upload/retry/update/download, compare exact hashes and elapsed times; report result.

## Verification evidence

- Backend 69 related regression cases verified, including HTTP 409 fencing during credential rotation and lease-expiry recovery. Exact-version streaming and scoped progress tests passed again before submission (4 and 10 tests).
- Frontend 58 targeted tests passed with `--maxWorkers=1 --no-file-parallelism`, avoiding a 5-second component initialization timeout under concurrent machine load. Production build and Vue typecheck passed. Existing bundle size/annotation warnings remain.
- Read-only independent review approved backend and frontend integrity, scope, compatibility and lifecycle behavior.
- Actual local page, test02: new 82,671-byte PNG to AVAILABLE in 6.794 seconds; update to 739-byte blue PNG in 2.777 seconds; failed upload retry with 82,671 bytes in 4.656 seconds. All used STREAM_SHA256 and created no Batch checksum job. Old retry failure hidden; prior image recycled via existing 30-day mechanism; no active test02 uploads remained.
- Initial download SHA-256: 2d8f77e589abefd3330d165c69547fe3c8e40b6fffdcb917cf22233d4a5eda20. Updated download SHA-256: 3d865407d7afd44176845941dd69d755e16e495c43ba4fbd2ec1fbe4f1f2b90d. Both match fixtures exactly.
- Applied to local main checkout/Vite and rebuilt backend container with every existing environment variable preserved. No AWS policy changes.
