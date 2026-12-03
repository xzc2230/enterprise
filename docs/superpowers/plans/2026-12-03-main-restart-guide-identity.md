# Main restart and verified permission-guide identity

User requests local main synchronization, restarting both services and page testing, plus automatic application ARN generation and AWS account-ID guidance.

- [x] Synchronize clean main checkout from origin/main by fast-forward (cd1c316).
- [ ] Add read-only GET /api/aws/storage-configs/{id}/identity using stored credentials and STS GetCallerIdentity; require storage-test permission and existing write-scope visibility, fence credential version changes, never expose credentials or raw provider messages.
- [ ] Guide automatically fills verified AWS account/real IAM user ARN and server role name. Manual account + IAM user path also generates an ARN, clearly marked unverified. Explain the 12-digit account ID and console/CLI retrieval with official references.
- [ ] Regression-test identity success, account mismatch, scope, provider failure and in-flight credential changes; frontend auto-fill, manual generation and failure handling. Build.
- [ ] Commit and fast-forward local main to the enhancement. Package backend from main, preserve every existing runtime secret/environment variable, restart backend and Vite from the main checkout.
- [ ] Actually test test02 diagnostics and identity/JSON generation in the page, confirm services respond and record results.
