# All upload sizes use stream SHA-256

User explicitly requests files over 8 MiB to use streaming SHA-256 instead of Batch, with actual upload/download validation. This supersedes the previous small-file-only optimization.

All newly confirmed uploads independently hash the exact S3 object version, pinned to owner, ETag, version, metadata and byte count. Existing S3 native full-object SHA-256 may still be used as independently provided evidence. Do not create or poll Batch checksum jobs for uploads; retain historical receipts, and convert unfinished old Batch upload sessions to streaming without deleting audit evidence. Migration-related Batch behavior is outside this change.

Keep an 8 MiB threshold only for inline vs background execution, not verification algorithm choice. Larger uploads return UPLOADING/VERIFYING promptly and run in a bounded two-worker executor with a bounded queue, no duplicate session dispatch, and durable scheduler recovery if dispatch fails. Renew fenced leases and persist verified byte counts periodically. Streaming uses a fixed 64 KiB buffer, exact length bounds, per-read transport timeouts and an overall 15-minute budget. Abort the S3 stream on mismatch, lease loss or timeout. Never publish before digest verification and existing current-version/publication fences.

Add safe optional verifiedBytes/totalBytes to upload progress; show streaming verification percentage and elapsed time. Preserve final-ID polling, same-key confirmation retries and reference-safe image updates. Update guide copy for uploads while retaining any permissions still needed by other operations and historical records.

Validate >8 MiB streaming, mismatch/truncation/version changes, periodic progress and lease loss, async queue/dedup/recovery, legacy Batch upload conversion and no Batch invocation. Apply locally preserving all runtime environment values; actually upload and download a >8 MiB fixture through test02 and compare SHA-256. Publish only on explicit user request.
