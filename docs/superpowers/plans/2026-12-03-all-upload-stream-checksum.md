# All Upload Streaming Checksum Implementation Plan

> Execute through subagent-driven-development with independent ownership and final review.

**Goal:** Remove Batch from upload verification for every supported file size while retaining bounded resource usage and integrity fencing.

**Architecture:** Generalize bounded S3 exact-version streaming; asynchronously dispatch large verification to a bounded executor, retain durable journal recovery, report periodic byte progress.

**Tech stack:** Java 21/Spring/AWS SDK v2/MySQL, Vue 3/Vitest/JUnit.

## Constraints
- Preserve API paths, upload size policy (10 GiB default), integrity/reference/version guards, old completed receipts and unrelated migration code.
- No AWS permission expansion, no secrets/provider messages in progress, no automatic GitHub push.
- Keep user-owned diagnostic files and docs/aws untouched.

## Tasks
- [x] TDD: generalize exact-version stream hashing beyond 8 MiB with lease callbacks, bounded memory/timeout and abort tests.
- [x] TDD: remove upload Batch execution; add bounded asynchronous dispatch, periodic fenced progress/lease renewal and legacy session conversion, regression tests.
- [x] TDD: expose verified bytes and streaming percentage; update upload guidance and preserve progress/retry UX.
- [x] Review spec/security/quality and run integrated backend/frontend checks.
- [x] Apply locally and test a >8 MiB test02 upload/download; verify bytes, SHA-256, method, no Batch job and timings.

## Validation

- Backend: 81 related cases evaluated (9 streaming, 12 progress, 2 executor, 47 upload, 11 metadata contracts). Two old recovery tests were adapted to execute the newly queued work deterministically; both passed on rerun. Final packaging reran 25 focused cases successfully.
- Frontend: 62 targeted tests, Vue typecheck and production build passed. Existing bundle warnings remain.
- Independent review approved the implementation with no Critical/Important findings. Periodic intermediate heartbeat timing was statically reviewed; initial/final lease renewal and loss-of-lease rejection have test coverage.
- Local backend rebuilt with all existing runtime environment variables preserved. No AWS IAM/bucket changes.
- Real test02 upload: `all-stream-17MiB-20261203.bin`, file42, 17,825,792 bytes (17 MiB), two uploaded parts of 16 MiB and 1 MiB. Confirmation returned UPLOADING in 1.555s; observations progressed VERIFYING to AVAILABLE at 12.44s from test start. Journal upload-to-available duration9.081s; page reports streamed verification2s.
- Method STREAM_SHA256; verifiedBytes=totalBytes=17,825,792; no jobId and zero Batch checksum receipts.
- API download and a separate actual page download both matched the source SHA-256 `ec50baf7fce21cbdb746f461b49328154ecce497b9fb1f5675ee13704c605bc4` and byte length. Page showed 可用 / 流式 SHA-256 and no console errors.
- Live tests cover17 MiB; multi-GiB performance is not inferred from that sample. Upload size policy is unchanged.
