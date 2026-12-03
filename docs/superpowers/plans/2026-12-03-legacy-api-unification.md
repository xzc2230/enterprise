# Legacy API unification implementation plan

> Execute with subagent-driven-development, test-driven-development and verification-before-completion. User approved keeping current file/release capabilities behind the original upload/config endpoints, including changing the page and testing the entire flow.

**Goal:** Old version upload/config routes operate on the current scoped file center and release records; both management pages use that single business source.

**Architecture:** Reuse existing multipart journal, streaming verifier, project authorization and release transitions. Original routes translate old fields/envelopes to the current domain. Keep existing `/api/aws` routes as compatibility aliases so existing clients do not break. Directory, storage, project and billing routes have no legacy equivalent and stay unchanged. Client `/api/v1/version` contract stays unchanged.

**Tech stack:** Spring Boot 3, Java 21, MyBatis/JDBC/MySQL, Vue 3/TypeScript, Vitest, MockMvc/Testcontainers, actual local service/S3 testing.

## Constraints and interfaces

- No credential output, IAM changes, unrelated deletions, forced pushes or automatic remote publishing.
- Keep project authorization and ownership/version/integrity fences. No caller may bypass these by using legacy paths. Resolve a missing project only if the authorized merchant has an unambiguous eligible project; reject ambiguity with a specific error.
- Old `/version/upload/package` and `/hot` accept multipart `file`, optional projectId/folderId/merchantNo and retryFileId/replaceFileId; upload into the file center using current journal/verification. Return old result fields objectKey/url/size/md5 plus fileId/status/progress. No file.getBytes for entire large uploads. Large uploads can return accepted while verification runs.
- Old namespace `/version/upload/initiate`, `/{id}/parts/sign`, `/{id}/complete`, `/{id}/abort`, `/files/{fileId}/abort` aliases the existing direct upload lifecycle. The current page uses these paths to preserve direct S3 speed and progress.
- `/version/config/list`, `/{id}`, POST/PUT base, PUT `/{id}/publish`, POST `/{id}/copy` operate on current releases. Support old names configType and old lowercase statuses, plus projectId/files and current release fields; preserve AjaxResult and TableDataInfo envelopes. Add offline under the old namespace. Draft deletion must enforce references/audit/project locks; no destructive published release deletion.
- Never guess IDs across unrelated legacy/new tables. Document authoritative returned release IDs and safely handle historical mappings if needed.
- Upload returned fileId or a scoped existing-file download URL binds a release; no arbitrary URL fetching or importing new unverified external objects.
- Existing client lookup must read the same published records. Existing legacy source migration rules must not be bypassed silently.

## Tasks

- [x] 1. Upload adapter: failing backend tests for old multipart endpoints, alias paths, project ambiguity and authorization; implement with existing upload service; run targeted tests. Files: VersionUploadController, AwsUploadController, new LegacyUploadService/context helper and S3ObjectGateway bounded part upload if needed; dedicated tests.
- [x] 2. Config adapter: failing tests for legacy field/envelope mapping, scoped CRUD/publish/copy/offline, invalid/foreign files, ambiguous project and consistent client reads; implement current-release facade and original controller; preserve guards. Files: VersionConfigAdminController, new LegacyVersionConfigService/DTO/controller tests and minimal release draft-delete support if justified.
- [x] 3. Frontend adapters: failing route/envelope tests; move current upload and release API clients to old routes; keep current UI types/progress/retry/image replacement; adapt old config page project/file selection/upload so it works without global S3. Verify permission routing and menu labels.
- [x] 4. Review each task for contract/security consistency, fix important issues, then review the combined branch. Run meaningful backend integration, upload/config/client compatibility and frontend tests/build.
- [x] 5. Sync only task files to the local running main checkout after validation; package/redeploy preserving environment and credentials. Test real S3 upload/download with old routes, publish an isolated test release and inspect client response without replacing production dimensions; exercise retry and image update and verify download hashes. Test current UI controls and network paths using CUA. Record exact outcomes/limitations.

## Execution record

- Initial state: feature/aws-file-center at 472a54f, main matches, only pre-existing untracked LocalStorageOwnerDiagnosticTest.java and docs/aws/; preserve them.
- Approved design: original names and envelopes with an adapter to existing domain services; no rollback to old storage implementation.
- Execution complete: backend 58 unit + 26 database integration checks; frontend 78 checks and build; real legacy multipart/direct S3 verification/download, client version publication/download/offline, page save/publish/offline/download verified. See progress.md for exact records and browser file chooser limitation.
