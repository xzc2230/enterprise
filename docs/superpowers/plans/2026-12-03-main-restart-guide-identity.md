# Main restart and verified permission-guide identity

User requests local main synchronization, restarting both services and page testing, plus automatic application ARN generation and AWS account-ID guidance.

- [x] Synchronize clean main checkout from origin/main by fast-forward (cd1c316).
- [x] Added scoped read-only identity endpoint using saved credentials and STS; credential-version/account fences and sanitized failures covered by tests.
- [x] Guide autofills verified account/user ARN and server role name. Manual username/path updates ARN and marks it unverified. Added account-ID meaning, console menu, IAM summary, STS Account/Arn and CloudShell identity caveat with official references.
- [x] Backend: 45 storage-controller + 5 identity-service + 4 diagnostics tests passed. Frontend: 15 targeted tests passed in both feature and main checkouts; builds passed.
- [x] Code committed as b1ce4c5 and fast-forwarded into local main. Backend packaged from D:/workspace main and recreated with every previous environment value preserved. Main frontend dependencies installed from lockfile; Vite restarted from main on 127.0.0.1:5173 (PID 36172). Backend startup confirmed on 8080 with compose working directory pointing to main.
- [x] Real page test after restart: test02 HeadBucket passed 1263 ms, STS passed 82 ms, version inventory passed 337 ms. Guide automatically identified account 108750423331 and arn:aws:iam::108750423331:user/zechu, generated all five base JSON tabs without manual ARN entry. Manual guide-check-user produced the corresponding unverified ARN; re-identification restored zechu. Bucket-policy JSON copy succeeded. Test remains read-only; no AWS policy or object changes performed.
