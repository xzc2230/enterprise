# Legacy API unification

Approved: keep current file center/stream verification/releases and expose them through old upload/version-config routes; page uses old APIs; test complete flow.

- [x] Inspect current and legacy contracts; write implementation plan.
- [x] Upload/controller aliases and bounded multipart facade with scoped project resolution.
- [x] Config/release facade, durable API ID mapping and safe draft deletion.
- [x] Shared old/new management page and legacy route/envelope frontend adapters.
- [x] Review combined authorization, scope, lifecycle and compatibility.
- [x] Backend/frontend regression, build, local deployment and real S3/client flow; page publish/offline/download verified. Browser file chooser automation failed; actual upload verified through real HTTP instead.

Detailed plan: docs/superpowers/plans/2026-12-03-legacy-api-unification.md.
