# Legacy API unification progress

- Approved design and implementation plan written.
- Upload/config implementation delegated with isolated file ownership using subagent-driven-development skill.
- Frontend route/envelope regression: 6 tests reproduced failure, then passed after switching to old namespace.
- Backend workspace selection controller and frontend clients added to keep old roles project-scoped.
- Final backend unit regression: 58 passed; database integration: 26 passed, including client version compatibility.
- Frontend regression across files/uploader/releases/adapters/errors: 78 passed; production build passed. Nginx syntax and HTML/API routing checks passed.
- Reviewed and fixed publishing-only role regression; standalone publish no longer requires an edit/save.
- Local main sources synced and backend redeployed preserving every runtime environment value. Flyway V1.6.2 applied.
- Real test02 old multipart flow: 16 checks passed; failed46 hidden after retry47, replacement48 downloadable, ZIP49 AVAILABLE with STREAM_SHA256; config/release creation/edit/publish/copy/delete/offline verified.
- Real legacy direct-S3 aliases: file53, 9,437,308 bytes, AVAILABLE observed at 7.045 s; downloaded length and SHA-256 match.
- User explicitly approved isolated merchant compat-e2e-20261203 and admin scope. Project4/config3 created through normal capability verification. File52 uploaded via old endpoint; config16/release4 published, unchanged client endpoint returned version9.9.0, download matched, offlining removed update. Existing default projects unchanged.
- Browser: /version/config refresh fixed; narrow drawer fixed; UI created/published/offlined isolated version7.7.0; updated image48 downloaded and SHA-256 matched. File chooser setFiles hung/expired; no browser upload success claimed. Actual HTTP multipart/direct upload covered separately.
- Original default project test/guiyin still triggers ORIGINAL_VERSION_UNPROVEN during upload; no storage-policy bypass or AWS permission changes made. Test02 and isolated project use config3 successfully.

## test/guiyin recovery (subsequent user request)

- Confirmed root cause directly in AWS: unversioned guiyin bucket and no recognized object/publication namespace protection. Credential account matches verified owner; object ownership is BucketOwnerEnforced.
- Enabled guiyin versioning at 20:13:23 Asia/Shanghai; AWS read-back Enabled. Waited until after20:28:24 per first-enable propagation guidance.
- Added absent CORS for http://127.0.0.1:5173 only, GET/PUT/HEAD, ETag/version/checksum response exposure. Local preflight200; unapproved origin403.
- Upload/version-proof regression65 passed; no application code or integrity-guard changes required.
- Real old multipart flow passed15 assertions: ZIP file55 (9,437,308 bytes) AVAILABLE with actual S3 VersionID/STREAM_SHA256 in guiyin/config1; availability observed33.809s. Old config19/native release5 published; unchanged client endpoint returned version1.0.0; admin/client downloads matched SHA-256. Offlining removed client update and revoked former client grant403; file stayed AVAILABLE. Test channel guiyin-1203122843; unrelated channels unchanged.
- Real old direct-upload lifecycle passed5 assertions: image56 AVAILABLE with S3 version; actual S3 PUT accepts local Origin and exposes ETag; download hash matches.
- All temporary credential-bearing diagnostics/test scripts remain ignored under backend/target. Historical manual-review failure receipts remain intact. Root cause and final evidence documented under docs/operations/2026-12-03-guiyin-upload-repair.md.
