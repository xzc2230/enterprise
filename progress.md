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
