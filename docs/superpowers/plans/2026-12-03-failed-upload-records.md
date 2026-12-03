# Failed upload record repair

User requested automatic removal after a successful retry, working rename/retry for failures, and cleanup of existing test02 failures. Execute inline in the existing worktree.

Design: retain FAILED upload metadata and cleanup journals for audit, add a dismissal timestamp excluded from file listings. Never restore a failed object as AVAILABLE. Rename only the display name for FAILED/UPLOAD. Add optional retryFileId to initiation; validate project/folder/source state, pin the failed source, and dismiss it transactionally only after verified success. Existing image replacement remains subject to release protection. Same-name available images route to the existing update confirmation, retaining retryFileId. Other collisions permit a new upload name.

- [x] Added backend regression coverage for rename, dismissal guards, successful retry dismissal and unsuccessful retry retention; frontend coverage for collision routing, retryFileId and removal.
- [x] Added V1.6.1 migration and mapper/service/controller handling. Optional retryFileId is omitted for existing request serialization.
- [x] Added UI removal action and retry source propagation; retained referenced-image protection. Page testing found polling cleared batch selection; polling now pauses while rows are selected.
- [x] Backend: 41 upload tests and 11 metadata tests passed. Frontend: 28 tests passed; final production build passed.
- [x] Deployed local backend preserving every existing environment value. In-page rename/retry created file28 AVAILABLE and auto-dismissed failure15. Same-name retry/update created file29 AVAILABLE, recycled original27 and auto-dismissed failure16. Both downloads matched the local red PNG SHA-256. Removed remaining eight failures through UI batch removal. Legacy session14/file9 was safely expired with operator audit, recovered to ABORTED, then removed through UI. Final test02 directory contains six AVAILABLE files, zero FAILED and zero UPLOADING.
