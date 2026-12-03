# Upload verification latency optimization

User approved the diagnosis and proposed optimization with “按优化来”. Preserve API paths, integrity checks, publication reference protection, retry cleanup and version fencing.

Small files up to 8 MiB use an independently streamed SHA-256 of the exact S3 object version after multipart completion when native FULL_OBJECT SHA-256 is unavailable. Pin ETag and owner, validate response identity, metadata and byte count, enforce request/body bounds, and retain the existing final-current-version check. Larger files and existing Batch jobs retain the Batch path. Do not trust metadata hashes as proof.

Add optional `uploadProgress` to file list/detail responses without changing the database status enum. Fields: `phase`, `method`, `startedAt`, `verificationStartedAt`, `updatedAt`, `elapsedSeconds`, `errorCode`, `jobId`, `slow`. Phase reflects UPLOADING/CONFIRMING/VERIFYING/AVAILABLE/FAILED/ABORTING; method reflects S3_NATIVE/STREAM_SHA256/S3_BATCH when known. Expose only scoped metadata, never provider exception text, credentials or signed URLs. No schema migration.

The list and detail distinguish transfer from confirmation and verification. Verification cannot be aborted using the transfer abort control. The uploader follows the created file by ID to AVAILABLE/FAILED, refreshes current state, shows elapsed time, recovers from polling errors, and cancels timers/requests on unmount without aborting already committed objects. Slow does not mean failed. Do not remove the Batch integrity check for large files.

Validate bounded streaming with unit tests, confirm/upload/retry/replacement and progress authorization with integration tests, frontend polling and lifecycle tests, build, and actual test02 UI upload/update/download with hash comparison and recorded elapsed times. Apply tested changes to local main checkout and preserve runtime environment. GitHub push is not part of this request.
