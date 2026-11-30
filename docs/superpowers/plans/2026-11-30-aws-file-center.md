# AWS Enterprise File Center Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a RuoYi-authenticated, multi-tenant AWS S3 file center with project folders, reusable release files, an unchanged client version API, metered downloads, and project-level estimated bills.

**Architecture:** MySQL owns business metadata and virtual folder relationships while S3 stores immutable objects. New administrative and download APIs use `/api/aws/**`; the existing `GET /api/v1/version` contract remains unchanged and is backed by release records through a compatibility adapter. Cross-system operations use durable task records and idempotent retries rather than distributed transactions.

**Tech Stack:** Java 21, Spring Boot 3.2.12, Spring Security, JWT, MyBatis, Flyway, Redis, Redisson, AWS SDK v2 S3, MySQL 8, Vue 3, TypeScript, Vite, Element Plus, JUnit 5, Mockito, Testcontainers, LocalStack.

## Global Constraints

- Complete the AI Factory requirement, API, backend, and frontend design gates before changing business code.
- One merchant owns many projects; each project binds exactly one active AWS storage configuration.
- All new HTTP paths start with `/api/aws/`; only the existing `GET /api/v1/version` stays outside that prefix.
- Preserve the current client version request parameters, headers, response fields, and error shape.
- S3 object keys are immutable and independent of user-visible folder and file names.
- Files may be referenced by multiple releases.
- Published release references prevent recycle; all remaining references prevent physical deletion.
- Recycled files are retained for 30 days.
- Bills are explicitly labeled as platform estimates, not AWS settlement invoices.
- AWS credentials are encrypted at rest and never returned by an API or written to logs.
- Large file bytes never pass through the Spring Boot process; browsers upload directly with multipart presigned URLs.
- Use TDD for every behavior change; run the narrow test before the full module suite.
- The workspace is currently not a Git repository. Do not initialize or attach Git without user authorization; execute listed commit steps only after a repository exists.

---

## File Structure

### Backend packages

```text
backend/src/main/java/com/ruoyi/auth/
  controller/AuthController.java
  domain/SysUser.java
  domain/LoginRequest.java
  domain/LoginResponse.java
  mapper/SysUserMapper.java
  security/JwtAuthenticationFilter.java
  security/JwtService.java
  security/LoginUser.java
  service/AuthService.java

backend/src/main/java/com/ruoyi/aws/
  common/AwsErrorCode.java
  common/AwsOperationType.java
  controller/AwsStorageConfigController.java
  controller/AwsProjectController.java
  controller/AwsFolderController.java
  controller/AwsFileController.java
  controller/AwsUploadController.java
  controller/AwsReleaseController.java
  controller/AwsDownloadController.java
  controller/AwsBillController.java
  controller/AwsPriceRuleController.java
  domain/AwsStorageConfig.java
  domain/AwsProject.java
  domain/AwsFolder.java
  domain/AwsFileObject.java
  domain/AwsOperationTask.java
  domain/AwsRelease.java
  domain/AwsReleaseFile.java
  domain/AwsDownloadRecord.java
  domain/AwsUsageDaily.java
  domain/AwsPriceRule.java
  domain/AwsProjectBill.java
  domain/AwsProjectBillDetail.java
  dto/...
  mapper/...
  service/AwsStorageConfigService.java
  service/AwsProjectService.java
  service/AwsFolderService.java
  service/AwsFileService.java
  service/AwsMultipartUploadService.java
  service/AwsReleaseService.java
  service/AwsDownloadService.java
  service/AwsUsageService.java
  service/AwsBillingService.java
  service/AwsReconciliationService.java
  storage/S3ClientFactory.java
  storage/S3ObjectGateway.java
  storage/AwsCredentialCipher.java
  job/AwsRecyclePurgeJob.java
  job/AwsUsageAggregationJob.java
  job/AwsBillingJob.java
  job/AwsReconciliationJob.java
```

### Backend resources and tests

```text
backend/src/main/resources/db/migration/V1.1.0__create_ruoyi_auth_tables.sql
backend/src/main/resources/db/migration/V1.2.0__create_aws_file_center.sql
backend/src/main/resources/db/migration/V1.3.0__migrate_version_configs_to_releases.sql
backend/src/main/resources/mapper/auth/SysUserMapper.xml
backend/src/main/resources/mapper/aws/*.xml
backend/src/test/java/com/ruoyi/auth/...
backend/src/test/java/com/ruoyi/aws/...
backend/src/test/resources/application-test.yml
```

### Frontend

```text
frontend/src/api/auth.ts
frontend/src/api/aws/storage.ts
frontend/src/api/aws/project.ts
frontend/src/api/aws/folder.ts
frontend/src/api/aws/file.ts
frontend/src/api/aws/upload.ts
frontend/src/api/aws/release.ts
frontend/src/api/aws/billing.ts
frontend/src/stores/auth.ts
frontend/src/router/guard.ts
frontend/src/views/login/index.vue
frontend/src/views/aws/storage/index.vue
frontend/src/views/aws/project/index.vue
frontend/src/views/aws/files/index.vue
frontend/src/views/aws/files/components/ProjectTree.vue
frontend/src/views/aws/files/components/FileTable.vue
frontend/src/views/aws/files/components/FileDetail.vue
frontend/src/views/aws/files/components/MultipartUploader.vue
frontend/src/views/aws/release/index.vue
frontend/src/views/aws/release/components/ReleaseForm.vue
frontend/src/views/aws/billing/index.vue
frontend/src/views/aws/billing/detail.vue
frontend/src/types/aws.ts
```

---

### Task 1: Complete AI Factory gates

**Files:**
- Create: `.ai-factory/requirements/FEATURE-aws-file-center.md`
- Create: `.ai-factory/api/contracts/FEATURE-aws-file-center-api-design.md`
- Create: `.ai-factory/api/openapi/aws-file-center-api.yaml`
- Create: `.ai-factory/backend/developments/aws-file-center/00-backend-design.md`
- Create: `.ai-factory/backend/developments/aws-file-center/01-database-design.md`
- Create: `.ai-factory/backend/developments/aws-file-center/02-cache-kafka-design.md`
- Create: `.ai-factory/frontend/developments/aws-file-center/00-frontend-design.md`
- Create: `.ai-factory/frontend/developments/aws-file-center/02-page-structure.md`
- Create: `.ai-factory/frontend/developments/aws-file-center/03-component-split.md`
- Reference: `docs/superpowers/specs/2026-11-30-aws-file-center-design.md`

**Interfaces:**
- Consumes: the approved design specification.
- Produces: approved AI Factory artifacts that authorize Tasks 2–16.

- [ ] **Step 1: Create the requirement with measurable acceptance criteria**

Set `status: reviewing` and include the exact ten confirmed decisions from the design specification, isolation rules, 30-day recycle policy, estimated-bill disclaimer, and original API compatibility requirement.

- [ ] **Step 2: Write the OpenAPI contract**

Define every endpoint listed in specification section 8, shared error response `{code,message,requestId}`, bearer authentication for administrative endpoints, and the explicit unauthenticated token contract for the download endpoint.

- [ ] **Step 3: Write backend and database designs**

List every table, unique key, status enum, transaction boundary, Redis key, retry rule, and scheduled job from the approved specification. State that Kafka is not required for version 1; durable MySQL task rows provide retries.

- [ ] **Step 4: Write frontend designs**

Specify the confirmed three-column file manager, route permissions, loading/empty/error states, multipart progress states, and billing disclaimer placement.

- [ ] **Step 5: Validate documents and pause for approval**

Run:

```powershell
rg -n "^status:|/api/aws/|/api/v1/version|30 days|30 天|估算" .ai-factory/requirements/FEATURE-aws-file-center.md .ai-factory/api/contracts/FEATURE-aws-file-center-api-design.md .ai-factory/backend/developments/aws-file-center .ai-factory/frontend/developments/aws-file-center
```

Expected: all new API paths use `/api/aws/`, the compatibility API is `/api/v1/version`, and no document remains `draft` after human approval.

- [ ] **Step 6: Commit after human approval**

```bash
git add .ai-factory/requirements/FEATURE-aws-file-center.md .ai-factory/api .ai-factory/backend/developments/aws-file-center .ai-factory/frontend/developments/aws-file-center
git commit -m "docs: approve aws file center design"
```

---

### Task 2: Establish backend test infrastructure

**Files:**
- Modify: `backend/pom.xml`
- Create: `backend/src/test/resources/application-test.yml`
- Create: `backend/src/test/java/com/ruoyi/testsupport/MySqlRedisIntegrationTest.java`

**Interfaces:**
- Consumes: Java 21 and Docker.
- Produces: a reusable Testcontainers base with `MySQLContainer<?> mysql()` and `GenericContainer<?> redis()`.

- [ ] **Step 1: Write a failing context test**

```java
@SpringBootTest
@ActiveProfiles("test")
class MySqlRedisIntegrationTest {
    @Test void startsApplicationAgainstContainers() { }
}
```

- [ ] **Step 2: Run the test and verify the missing container configuration failure**

Run:

```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk-21'; mvn -Dtest=MySqlRedisIntegrationTest test
```

Expected: FAIL because test datasource and Redis properties are not registered.

- [ ] **Step 3: Add test dependencies and container base configuration**

Add `org.testcontainers:junit-jupiter`, `org.testcontainers:mysql`, and `org.awaitility:awaitility` with test scope. Register dynamic datasource and Redis properties through `@DynamicPropertySource`.

- [ ] **Step 4: Run the focused and full suites**

```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk-21'; mvn -Dtest=MySqlRedisIntegrationTest test
$env:JAVA_HOME='C:\Program Files\Java\jdk-21'; mvn test
```

Expected: context test PASS; full build PASS with at least one executed test.

- [ ] **Step 5: Commit**

```bash
git add backend/pom.xml backend/src/test
git commit -m "test: add backend integration test foundation"
```

---

### Task 3: Replace placeholder security with RuoYi JWT authentication

**Files:**
- Modify: `backend/pom.xml`
- Modify: `backend/src/main/java/com/ruoyi/framework/config/WebSecurityConfig.java`
- Modify: `backend/src/main/java/com/ruoyi/framework/security/PermissionService.java`
- Modify: `backend/src/main/java/com/ruoyi/common/core/controller/BaseController.java`
- Create: `backend/src/main/resources/db/migration/V1.1.0__create_ruoyi_auth_tables.sql`
- Create: `backend/src/main/java/com/ruoyi/auth/**`
- Create: `backend/src/main/resources/mapper/auth/SysUserMapper.xml`
- Test: `backend/src/test/java/com/ruoyi/auth/AuthControllerIntegrationTest.java`
- Test: `backend/src/test/java/com/ruoyi/auth/PermissionServiceTest.java`

**Interfaces:**
- Produces: `POST /api/aws/auth/login`, `GET /api/aws/auth/me`, `JwtService.issue(LoginUser)`, `JwtService.parse(String)`, and real `@ss.hasPermi(String)` evaluation.
- Produces principal type: `LoginUser(Long userId, String username, Set<String> permissions)`.

- [ ] **Step 1: Write failing authentication tests**

```java
@Test void awsEndpointRejectsAnonymousUser() throws Exception {
    mvc.perform(get("/api/aws/projects")).andExpect(status().isUnauthorized());
}

@Test void loginReturnsBearerToken() throws Exception {
    mvc.perform(post("/api/aws/auth/login").contentType(APPLICATION_JSON)
        .content("{\"username\":\"admin\",\"password\":\"Admin123!\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.accessToken").isNotEmpty());
}
```

- [ ] **Step 2: Run tests to verify current permit-all behavior fails expectations**

Run: `mvn -Dtest=AuthControllerIntegrationTest,PermissionServiceTest test`

Expected: FAIL because authentication endpoints and real permission checks do not exist.

- [ ] **Step 3: Add RuoYi-compatible auth tables and seed an environment-controlled administrator**

Create `sys_user`, `sys_role`, `sys_user_role`, and `sys_role_permission`. Do not embed a production password in Flyway. The local profile may seed a BCrypt hash through a local-only migration or startup initializer guarded by `app.auth.bootstrap-enabled=true`.

- [ ] **Step 4: Implement JWT login and request filtering**

Use Spring Security's JOSE support. Store `app.auth.jwt-secret` only in environment-backed configuration, issue 30-minute access tokens, and load permissions into `SecurityContext` on every authenticated request.

- [ ] **Step 5: Replace security placeholders**

Configure:

```java
.requestMatchers("/api/aws/auth/login", "/api/v1/**", "/api/aws/files/*/download").permitAll()
.requestMatchers("/api/aws/**").authenticated()
.anyRequest().authenticated()
```

`PermissionService.hasPermi` must check the current `LoginUser.permissions`. `BaseController.getUsername()` must read the authenticated principal and throw when no principal exists.

- [ ] **Step 6: Verify login, denial, and permission enforcement**

Run: `mvn -Dtest=AuthControllerIntegrationTest,PermissionServiceTest test`

Expected: anonymous AWS request 401; valid login 200; missing permission 403; matching permission 200.

- [ ] **Step 7: Commit**

```bash
git add backend/pom.xml backend/src/main/java/com/ruoyi/auth backend/src/main/java/com/ruoyi/framework backend/src/main/java/com/ruoyi/common/core/controller/BaseController.java backend/src/main/resources/db/migration/V1.1.0__create_ruoyi_auth_tables.sql backend/src/main/resources/mapper/auth backend/src/test/java/com/ruoyi/auth
git commit -m "feat: add ruoyi jwt authentication and permissions"
```

---

### Task 4: Create AWS file-center schema and domain contracts

**Files:**
- Create: `backend/src/main/resources/db/migration/V1.2.0__create_aws_file_center.sql`
- Create: `backend/src/main/java/com/ruoyi/aws/domain/*.java`
- Create: `backend/src/main/java/com/ruoyi/aws/mapper/*.java`
- Create: `backend/src/main/resources/mapper/aws/*.xml`
- Test: `backend/src/test/java/com/ruoyi/aws/schema/AwsSchemaMigrationTest.java`

**Interfaces:**
- Produces the twelve tables defined in specification section 7.
- Produces mapper methods `selectById`, `selectList`, `insert`, `update`, and domain-specific lock/count methods.

- [ ] **Step 1: Write a failing schema test**

Assert that Flyway creates all twelve tables and unique indexes for project code, object key, daily usage, and bill period.

- [ ] **Step 2: Run the schema test**

Run: `mvn -Dtest=AwsSchemaMigrationTest test`

Expected: FAIL because `tb_aws_storage_config` does not exist.

- [ ] **Step 3: Add migration with constraints and indexes**

Use `BIGINT` identifiers, `DECIMAL(20,8)` money/rates, `BIGINT` byte counts, UTC timestamps for tokens and object events, and explicit state columns. Add indexes for project folder listing, project file listing, release dimension lookup, recycle purge time, operation retry time, download date, usage date, and billing period.

- [ ] **Step 4: Add focused domain objects and mapper XML**

Keep each domain object aligned one-to-one with its table. Do not put S3 calls or billing calculations inside domain objects.

- [ ] **Step 5: Verify migration and mapper loading**

Run: `mvn -Dtest=AwsSchemaMigrationTest test`

Expected: PASS with all tables and indexes present.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/resources/db/migration/V1.2.0__create_aws_file_center.sql backend/src/main/java/com/ruoyi/aws/domain backend/src/main/java/com/ruoyi/aws/mapper backend/src/main/resources/mapper/aws backend/src/test/java/com/ruoyi/aws/schema
git commit -m "feat: add aws file center data model"
```

---

### Task 5: Implement encrypted storage configurations

**Files:**
- Create: `backend/src/main/java/com/ruoyi/aws/storage/AwsCredentialCipher.java`
- Create: `backend/src/main/java/com/ruoyi/aws/storage/S3ClientFactory.java`
- Create: `backend/src/main/java/com/ruoyi/aws/service/AwsStorageConfigService.java`
- Create: `backend/src/main/java/com/ruoyi/aws/controller/AwsStorageConfigController.java`
- Create: `backend/src/main/java/com/ruoyi/aws/dto/StorageConfigRequest.java`
- Create: `backend/src/main/java/com/ruoyi/aws/dto/StorageConfigResponse.java`
- Test: `backend/src/test/java/com/ruoyi/aws/storage/AwsCredentialCipherTest.java`
- Test: `backend/src/test/java/com/ruoyi/aws/controller/AwsStorageConfigControllerTest.java`

**Interfaces:**
- `AwsCredentialCipher.encrypt(String): String`
- `AwsCredentialCipher.decrypt(String): String`
- `S3ClientFactory.create(AwsStorageConfig): S3Client`
- `AwsStorageConfigService.testConnection(long): StorageConnectionResult`

- [ ] **Step 1: Write tests proving encryption randomness and response redaction**

Assert two encryptions of the same secret differ, both decrypt correctly, and controller JSON contains `credentialsConfigured=true` without access or secret key fields.

- [ ] **Step 2: Run tests and observe failure**

Run: `mvn -Dtest=AwsCredentialCipherTest,AwsStorageConfigControllerTest test`

Expected: FAIL because cipher and endpoints do not exist.

- [ ] **Step 3: Implement AES-256-GCM envelope format**

Use an environment-provided 32-byte base64 master key. Store `version.iv.ciphertext.tag` as base64 segments and reject startup outside the local profile when the key is absent.

- [ ] **Step 4: Implement CRUD and connection testing**

Expose the six storage endpoints. `test` calls `headBucket`; map AWS permission, DNS, timeout, and missing-bucket errors to stable application codes.

- [ ] **Step 5: Run focused tests**

Expected: encryption, redaction, permission checks, and error mapping PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/com/ruoyi/aws/storage backend/src/main/java/com/ruoyi/aws/service/AwsStorageConfigService.java backend/src/main/java/com/ruoyi/aws/controller/AwsStorageConfigController.java backend/src/main/java/com/ruoyi/aws/dto backend/src/test/java/com/ruoyi/aws/storage backend/src/test/java/com/ruoyi/aws/controller/AwsStorageConfigControllerTest.java
git commit -m "feat: manage encrypted aws storage configurations"
```

---

### Task 6: Implement projects and tenant isolation

**Files:**
- Create: `backend/src/main/java/com/ruoyi/aws/service/AwsProjectService.java`
- Create: `backend/src/main/java/com/ruoyi/aws/service/AwsProjectAccessService.java`
- Create: `backend/src/main/java/com/ruoyi/aws/controller/AwsProjectController.java`
- Test: `backend/src/test/java/com/ruoyi/aws/service/AwsProjectServiceTest.java`
- Test: `backend/src/test/java/com/ruoyi/aws/controller/AwsProjectIsolationTest.java`

**Interfaces:**
- `AwsProjectAccessService.requireReadable(long projectId, LoginUser user): AwsProject`
- `AwsProjectAccessService.requireWritable(long projectId, LoginUser user): AwsProject`
- `AwsProjectService.create(ProjectRequest, String operator): long`

- [ ] **Step 1: Write failing uniqueness and isolation tests**

Test duplicate `merchantNo + projectCode`, disabled storage configuration, access to a foreign merchant project, and changing storage after files exist.

- [ ] **Step 2: Run tests and verify failure**

Run: `mvn -Dtest=AwsProjectServiceTest,AwsProjectIsolationTest test`

- [ ] **Step 3: Implement project CRUD and root folder creation**

Project creation and root-folder creation occur in one transaction. Project storage binding becomes immutable after the first file or bill; migration is a separate operation task.

- [ ] **Step 4: Enforce project access in a shared service**

Every subsequent AWS service must call `requireReadable` or `requireWritable` before mapper or S3 work.

- [ ] **Step 5: Verify tests and full suite**

Run: `mvn -Dtest=AwsProjectServiceTest,AwsProjectIsolationTest test` then `mvn test`.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/com/ruoyi/aws/service/AwsProjectService.java backend/src/main/java/com/ruoyi/aws/service/AwsProjectAccessService.java backend/src/main/java/com/ruoyi/aws/controller/AwsProjectController.java backend/src/test/java/com/ruoyi/aws
git commit -m "feat: add tenant-isolated storage projects"
```

---

### Task 7: Implement virtual folders and file metadata operations

**Files:**
- Create: `backend/src/main/java/com/ruoyi/aws/service/AwsFolderService.java`
- Create: `backend/src/main/java/com/ruoyi/aws/service/AwsFileService.java`
- Create: `backend/src/main/java/com/ruoyi/aws/controller/AwsFolderController.java`
- Create: `backend/src/main/java/com/ruoyi/aws/controller/AwsFileController.java`
- Test: `backend/src/test/java/com/ruoyi/aws/service/AwsFolderServiceTest.java`
- Test: `backend/src/test/java/com/ruoyi/aws/service/AwsFileRecycleTest.java`

**Interfaces:**
- `AwsFolderService.create(long projectId, Long parentId, String name, String operator): long`
- `AwsFolderService.move(long folderId, long targetParentId, String operator): void`
- `AwsFileService.rename(long fileId, String name, String operator): void`
- `AwsFileService.recycle(long fileId, String operator): void`
- `AwsFileService.restore(long fileId, long targetFolderId, String operator): void`

- [ ] **Step 1: Write failing folder invariant tests**

Cover sibling-name uniqueness, moving into self, moving into descendants, cross-project move rejection, root mutation rejection, and stale `path_cache` repair.

- [ ] **Step 2: Write failing recycle tests**

Cover published-reference rejection, historical-reference logical deletion, 30-day `purge_after`, restore collision, and physical-delete eligibility.

- [ ] **Step 3: Run tests to prove missing behavior**

Run: `mvn -Dtest=AwsFolderServiceTest,AwsFileRecycleTest test`.

- [ ] **Step 4: Implement transactional metadata operations**

Use row locks for moves and recursive descendant checks. File rename and same-project move update only MySQL metadata; they never call S3.

- [ ] **Step 5: Verify focused and full tests**

Expected: all folder and recycle invariants PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/com/ruoyi/aws/service/AwsFolderService.java backend/src/main/java/com/ruoyi/aws/service/AwsFileService.java backend/src/main/java/com/ruoyi/aws/controller/AwsFolderController.java backend/src/main/java/com/ruoyi/aws/controller/AwsFileController.java backend/src/test/java/com/ruoyi/aws/service
git commit -m "feat: add virtual folders and recycle-safe file metadata"
```

---

### Task 8: Implement browser-to-S3 multipart upload

**Files:**
- Create: `backend/src/main/java/com/ruoyi/aws/storage/S3ObjectGateway.java`
- Create: `backend/src/main/java/com/ruoyi/aws/service/AwsMultipartUploadService.java`
- Create: `backend/src/main/java/com/ruoyi/aws/controller/AwsUploadController.java`
- Create: `backend/src/main/java/com/ruoyi/aws/dto/UploadInitiateRequest.java`
- Create: `backend/src/main/java/com/ruoyi/aws/dto/UploadInitiateResponse.java`
- Create: `backend/src/main/java/com/ruoyi/aws/dto/UploadCompleteRequest.java`
- Test: `backend/src/test/java/com/ruoyi/aws/service/AwsMultipartUploadServiceTest.java`
- Test: `backend/src/test/java/com/ruoyi/aws/integration/S3MultipartIntegrationTest.java`

**Interfaces:**
- `initiate(UploadInitiateRequest, LoginUser): UploadInitiateResponse`
- `signParts(String uploadId, List<Integer> partNumbers, LoginUser): List<PartUrl>`
- `complete(String uploadId, UploadCompleteRequest, LoginUser): AwsFileObject`
- `abort(String uploadId, LoginUser): void`

- [ ] **Step 1: Write failing service tests**

Cover file-name collision, maximum configured size, MIME/extension allowlist, foreign project, duplicate idempotency key, part number bounds, ETag completion, and abort.

- [ ] **Step 2: Run focused tests**

Run: `mvn -Dtest=AwsMultipartUploadServiceTest test`.

- [ ] **Step 3: Implement immutable Object Key generation**

Generate `merchant/{merchantNo}/project/{projectCode}/objects/{yyyy}/{MM}/{uuid}` on initiation and never derive it from the display path.

- [ ] **Step 4: Implement presigned multipart operations**

Default part size is 16 MiB, URL lifetime is 15 minutes, and the completion call verifies S3 object size and ETag before changing the file from `UPLOADING` to `AVAILABLE`.

- [ ] **Step 5: Run LocalStack integration test**

Run: `mvn -Dtest=S3MultipartIntegrationTest test`.

Expected: initiate, upload two parts, complete, head object, and abort scenarios PASS without loading file bytes into the JVM heap.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/com/ruoyi/aws/storage/S3ObjectGateway.java backend/src/main/java/com/ruoyi/aws/service/AwsMultipartUploadService.java backend/src/main/java/com/ruoyi/aws/controller/AwsUploadController.java backend/src/main/java/com/ruoyi/aws/dto backend/src/test/java/com/ruoyi/aws
git commit -m "feat: add direct multipart s3 uploads"
```

---

### Task 9: Implement release records and migrate existing version data

**Files:**
- Create: `backend/src/main/resources/db/migration/V1.3.0__migrate_version_configs_to_releases.sql`
- Create: `backend/src/main/java/com/ruoyi/aws/service/AwsReleaseService.java`
- Create: `backend/src/main/java/com/ruoyi/aws/controller/AwsReleaseController.java`
- Create: `backend/src/main/java/com/ruoyi/aws/service/VersionReleaseCompatibilityService.java`
- Modify: `backend/src/main/java/com/ruoyi/version/service/impl/VersionConfigServiceImpl.java`
- Test: `backend/src/test/java/com/ruoyi/aws/service/AwsReleaseServiceTest.java`
- Test: `backend/src/test/java/com/ruoyi/aws/service/VersionApiCompatibilityTest.java`

**Interfaces:**
- `AwsReleaseService.publish(long releaseId, String operator): void`
- `AwsReleaseService.offline(long releaseId, String operator): void`
- `VersionReleaseCompatibilityService.getClientVersion(String merchantNo, String platform, String channel): ClientVersionResponse`

- [ ] **Step 1: Capture current version API behavior in characterization tests**

Assert merchant header/query precedence, package fields, hot fields, empty published data, disabled merchant error code, and JSON property names.

- [ ] **Step 2: Write failing release tests**

Cover unavailable files, files from another project, missing required roles, duplicate roles, concurrent publication, old-release offline transition, and cache eviction.

- [ ] **Step 3: Run tests before implementation**

Run: `mvn -Dtest=AwsReleaseServiceTest,VersionApiCompatibilityTest test`.

- [ ] **Step 4: Implement release transaction and row locking**

Lock the project/platform/channel/release-type dimension, set the old release `OFFLINE`, publish the draft, commit, then evict the existing version cache. Cache eviction failure creates a durable retry task.

- [ ] **Step 5: Migrate legacy rows idempotently**

Create one project per legacy merchant when missing, register legacy URL-only files as external file records, and map package/hot rows into releases without deleting `tb_version_config`.

- [ ] **Step 6: Switch only the client read path to the compatibility service**

Keep controller path and response classes unchanged. Administrative legacy endpoints remain available during the migration window but must be marked deprecated.

- [ ] **Step 7: Verify all compatibility tests**

Expected: byte-equivalent JSON field set for representative responses and no route changes.

- [ ] **Step 8: Commit**

```bash
git add backend/src/main/resources/db/migration/V1.3.0__migrate_version_configs_to_releases.sql backend/src/main/java/com/ruoyi/aws/service/AwsReleaseService.java backend/src/main/java/com/ruoyi/aws/service/VersionReleaseCompatibilityService.java backend/src/main/java/com/ruoyi/aws/controller/AwsReleaseController.java backend/src/main/java/com/ruoyi/version/service/impl/VersionConfigServiceImpl.java backend/src/test/java/com/ruoyi/aws
git commit -m "feat: add reusable-file release records"
```

---

### Task 10: Implement tokenized download gateway and usage events

**Files:**
- Create: `backend/src/main/java/com/ruoyi/aws/service/AwsDownloadTokenService.java`
- Create: `backend/src/main/java/com/ruoyi/aws/service/AwsDownloadService.java`
- Create: `backend/src/main/java/com/ruoyi/aws/controller/AwsDownloadController.java`
- Test: `backend/src/test/java/com/ruoyi/aws/service/AwsDownloadTokenServiceTest.java`
- Test: `backend/src/test/java/com/ruoyi/aws/controller/AwsDownloadControllerTest.java`

**Interfaces:**
- `issue(long fileId, Long releaseId, Duration ttl): String`
- `verify(String token, long requestedFileId): DownloadGrant`
- `redirect(long fileId, String token, HttpServletRequest): URI`

- [ ] **Step 1: Write failing token tests**

Cover signature tampering, expiry, wrong file, disabled project, recycled file, offline release policy, and missing object.

- [ ] **Step 2: Write failing controller tests**

Assert successful response is 302 with a short-lived S3 URL, invalid token is 401/403, Object Key is never exposed in an error, and one successful redirect produces one download record.

- [ ] **Step 3: Implement signed tokens and one-record-per-request idempotency**

Include token ID, file ID, optional release ID, project ID, issued time, and expiry. Store only a token hash where persistence is required.

- [ ] **Step 4: Replace release file URLs with gateway URLs**

The compatibility service continues returning `downloadUrl` and `manifestUrl`; values become `/api/aws/files/{fileId}/download?token=...`.

- [ ] **Step 5: Verify tests and security logs**

Run: `mvn -Dtest=AwsDownloadTokenServiceTest,AwsDownloadControllerTest,VersionApiCompatibilityTest test`.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/com/ruoyi/aws/service/AwsDownloadTokenService.java backend/src/main/java/com/ruoyi/aws/service/AwsDownloadService.java backend/src/main/java/com/ruoyi/aws/controller/AwsDownloadController.java backend/src/test/java/com/ruoyi/aws
git commit -m "feat: add metered aws download gateway"
```

---

### Task 11: Implement daily usage and estimated billing

**Files:**
- Create: `backend/src/main/java/com/ruoyi/aws/service/AwsUsageService.java`
- Create: `backend/src/main/java/com/ruoyi/aws/service/AwsBillingService.java`
- Create: `backend/src/main/java/com/ruoyi/aws/controller/AwsBillController.java`
- Create: `backend/src/main/java/com/ruoyi/aws/controller/AwsPriceRuleController.java`
- Create: `backend/src/main/java/com/ruoyi/aws/job/AwsUsageAggregationJob.java`
- Create: `backend/src/main/java/com/ruoyi/aws/job/AwsBillingJob.java`
- Test: `backend/src/test/java/com/ruoyi/aws/service/AwsUsageServiceTest.java`
- Test: `backend/src/test/java/com/ruoyi/aws/service/AwsBillingServiceTest.java`

**Interfaces:**
- `aggregateDaily(long projectId, LocalDate date): AwsUsageDaily`
- `calculateDaily(long projectId, LocalDate date): AwsProjectBill`
- `calculateMonthly(long projectId, YearMonth month): AwsProjectBill`
- `recalculate(long billId, String operator): AwsProjectBill`
- `freeze(long billId, String operator): void`

- [ ] **Step 1: Write failing usage tests**

Use exact fixtures for available and recycled bytes, completed uploads, successful redirects, repeated aggregation, and timezone boundaries. Assert the unique key prevents duplicate usage rows.

- [ ] **Step 2: Write failing money tests**

Use `BigDecimal` fixtures for GB-day conversion, request-unit conversion, currency-specific rounding, effective price dates, monthly sum, frozen bill rejection, and adjustment records.

- [ ] **Step 3: Run focused tests**

Run: `mvn -Dtest=AwsUsageServiceTest,AwsBillingServiceTest test`.

- [ ] **Step 4: Implement daily aggregation and billing**

Store raw units and calculated amounts in bill details. Every response and export includes `estimate=true` and the disclaimer “平台估算账单，不等同于 AWS 官方结算单”.

- [ ] **Step 5: Implement jobs with database locks**

Jobs acquire a per-date lock so multiple application instances cannot calculate the same period concurrently. Failed projects are isolated and retried without rolling back successful projects.

- [ ] **Step 6: Verify deterministic reruns**

Run the same aggregation and calculation twice; expected database row counts and monetary totals remain unchanged.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/com/ruoyi/aws/service/AwsUsageService.java backend/src/main/java/com/ruoyi/aws/service/AwsBillingService.java backend/src/main/java/com/ruoyi/aws/controller/AwsBillController.java backend/src/main/java/com/ruoyi/aws/controller/AwsPriceRuleController.java backend/src/main/java/com/ruoyi/aws/job backend/src/test/java/com/ruoyi/aws
git commit -m "feat: add project usage and estimated bills"
```

---

### Task 12: Implement reconciliation and recycle purge jobs

**Files:**
- Create: `backend/src/main/java/com/ruoyi/aws/service/AwsReconciliationService.java`
- Create: `backend/src/main/java/com/ruoyi/aws/job/AwsReconciliationJob.java`
- Create: `backend/src/main/java/com/ruoyi/aws/job/AwsRecyclePurgeJob.java`
- Test: `backend/src/test/java/com/ruoyi/aws/service/AwsReconciliationServiceTest.java`
- Test: `backend/src/test/java/com/ruoyi/aws/job/AwsRecyclePurgeJobTest.java`

**Interfaces:**
- `reconcileUploading(Instant cutoff): ReconciliationSummary`
- `retryDueOperations(Instant now, int limit): RetrySummary`
- `purgeEligible(Instant now, int limit): PurgeSummary`

- [ ] **Step 1: Write failing reconciliation tests**

Cover orphan S3 object, missing object for `AVAILABLE`, stale multipart upload, failed cache eviction, retry backoff, maximum attempts, and alert state.

- [ ] **Step 2: Write failing purge tests**

Cover 29-day retention, 30-day eligibility, active reference, historical reference, successful S3 deletion, missing S3 object, and transient S3 failure.

- [ ] **Step 3: Implement bounded batch processing**

Use `SELECT ... FOR UPDATE SKIP LOCKED`, deterministic exponential backoff, maximum 10 attempts, and error summaries capped to a safe length without credentials.

- [ ] **Step 4: Verify jobs are safe across three backend instances**

Run concurrent tests with two workers; each operation task and file is processed at most once.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/ruoyi/aws/service/AwsReconciliationService.java backend/src/main/java/com/ruoyi/aws/job/AwsReconciliationJob.java backend/src/main/java/com/ruoyi/aws/job/AwsRecyclePurgeJob.java backend/src/test/java/com/ruoyi/aws
git commit -m "feat: reconcile s3 state and purge recycled files"
```

---

### Task 13: Add frontend authentication and route permissions

**Files:**
- Modify: `frontend/package.json`
- Modify: `frontend/src/utils/request.ts`
- Modify: `frontend/src/directives/permission.ts`
- Modify: `frontend/src/router/index.ts`
- Modify: `frontend/src/layout/AdminLayout.vue`
- Create: `frontend/src/api/auth.ts`
- Create: `frontend/src/stores/auth.ts`
- Create: `frontend/src/router/guard.ts`
- Create: `frontend/src/views/login/index.vue`
- Test: `frontend/src/stores/auth.spec.ts`
- Test: `frontend/src/router/guard.spec.ts`

**Interfaces:**
- `useAuthStore().login(username, password): Promise<void>`
- `useAuthStore().hasPermission(permission): boolean`
- Axios sends `Authorization: Bearer <token>` and handles 401 by clearing state and navigating to login.

- [ ] **Step 1: Add Vitest and write failing auth-store tests**

Test token persistence, permission hydration, logout, 401 clearing, and redirect to the original protected route.

- [ ] **Step 2: Run tests to verify failure**

Run: `npm run test -- --run src/stores/auth.spec.ts src/router/guard.spec.ts`.

- [ ] **Step 3: Implement login, route guard, and real permission directive**

The directive removes unauthorized elements; route metadata declares required permissions; API errors never display raw AWS or server stack text.

- [ ] **Step 4: Verify tests and production build**

Run: `npm run test -- --run` and `npm run build`.

- [ ] **Step 5: Commit**

```bash
git add frontend/package.json frontend/package-lock.json frontend/src
git commit -m "feat: add authenticated admin routes"
```

---

### Task 14: Build storage, project, and three-column file-manager UI

**Files:**
- Create: `frontend/src/types/aws.ts`
- Create: `frontend/src/api/aws/storage.ts`
- Create: `frontend/src/api/aws/project.ts`
- Create: `frontend/src/api/aws/folder.ts`
- Create: `frontend/src/api/aws/file.ts`
- Create: `frontend/src/api/aws/upload.ts`
- Create: `frontend/src/views/aws/storage/index.vue`
- Create: `frontend/src/views/aws/project/index.vue`
- Create: `frontend/src/views/aws/files/index.vue`
- Create: `frontend/src/views/aws/files/components/ProjectTree.vue`
- Create: `frontend/src/views/aws/files/components/FileTable.vue`
- Create: `frontend/src/views/aws/files/components/FileDetail.vue`
- Create: `frontend/src/views/aws/files/components/MultipartUploader.vue`
- Test: `frontend/src/views/aws/files/FileManager.spec.ts`
- Test: `frontend/src/views/aws/files/MultipartUploader.spec.ts`

**Interfaces:**
- File manager route: `/aws/files`.
- `MultipartUploader` emits `completed: [AwsFileObject]`, `failed: [{fileName:string,message:string}]`, and `progress: [{fileName:string,percent:number}]`.

- [ ] **Step 1: Write failing component tests**

Cover project selection, lazy folder loading, breadcrumb navigation, file detail selection, permission-controlled actions, recycle confirmation, upload progress, pause/resume, abort, and expired-part URL refresh.

- [ ] **Step 2: Implement typed API clients**

All clients use `/api/aws/**`, share pagination/error types, and never include AWS credentials in browser persistence.

- [ ] **Step 3: Implement storage and project pages**

Credential fields are write-only. Storage edit displays “已配置” rather than masked secret characters. Project storage selection becomes read-only when the backend reports files or bills.

- [ ] **Step 4: Implement confirmed three-column layout**

Left: merchant/project tree, storage settings, recycle bin. Center: breadcrumb, search, toolbar, folders/files, batch selection. Right: metadata, storage, release references, monthly usage, cost estimate, and actions.

- [ ] **Step 5: Implement multipart uploader**

Use 16 MiB parts, maximum three concurrent part uploads per file, retry each failed part up to three times, refresh expired URLs, and call abort on user cancellation.

- [ ] **Step 6: Verify component tests and build**

Run: `npm run test -- --run` and `npm run build`.

- [ ] **Step 7: Commit**

```bash
git add frontend/src/types frontend/src/api/aws frontend/src/views/aws
git commit -m "feat: add three-column aws file manager"
```

---

### Task 15: Build release and billing UI

**Files:**
- Create: `frontend/src/api/aws/release.ts`
- Create: `frontend/src/api/aws/billing.ts`
- Create: `frontend/src/views/aws/release/index.vue`
- Create: `frontend/src/views/aws/release/components/ReleaseForm.vue`
- Create: `frontend/src/views/aws/billing/index.vue`
- Create: `frontend/src/views/aws/billing/detail.vue`
- Test: `frontend/src/views/aws/release/ReleaseForm.spec.ts`
- Test: `frontend/src/views/aws/billing/Billing.spec.ts`

**Interfaces:**
- Routes: `/aws/releases`, `/aws/bills`, `/aws/bills/:id`.
- Release form emits `saved: [releaseId:number]` and `published: [releaseId:number]`.

- [ ] **Step 1: Write failing release-form tests**

Cover project-scoped file selection, file roles, package/manifest requirements, draft save, publish confirmation, published immutability, copy, and offline.

- [ ] **Step 2: Write failing billing tests**

Cover merchant/project/period filters, estimate disclaimer, detail math display, unfreezed recalculation, frozen rejection, permission-controlled export, and currency formatting.

- [ ] **Step 3: Implement release pages**

Only `AVAILABLE` files from the selected project can be chosen. Show existing release references and warn before replacing the active release dimension.

- [ ] **Step 4: Implement billing pages**

Display raw quantity, unit, unit price, amount, currency, calculation time, status, and the permanent estimated-bill disclaimer.

- [ ] **Step 5: Verify all frontend tests and build**

Run: `npm run test -- --run` and `npm run build`.

- [ ] **Step 6: Commit**

```bash
git add frontend/src/api/aws frontend/src/views/aws/release frontend/src/views/aws/billing frontend/src/router frontend/src/layout
git commit -m "feat: add aws releases and project bills ui"
```

---

### Task 16: End-to-end verification, migration rehearsal, and release review

**Files:**
- Modify: `docker-compose.yml`
- Modify: `docker-compose.prod.yml`
- Modify: `docker/nginx/nginx.conf`
- Create: `backend/scripts/aws-file-center-smoke-test.ps1`
- Create: `.ai-factory/backend/developments/aws-file-center/07-test-log.md`
- Create: `.ai-factory/backend/developments/aws-file-center/08-code-review-report.md`
- Create: `.ai-factory/backend/developments/aws-file-center/09-security-review-report.md`
- Create: `.ai-factory/backend/developments/aws-file-center/10-acceptance-report.md`
- Create: `.ai-factory/backend/developments/aws-file-center/11-rollback-plan.md`
- Create: `.ai-factory/release/aws-file-center-release-review.md`

**Interfaces:**
- Produces an independently repeatable smoke test and release evidence.

- [ ] **Step 1: Add LocalStack to development Compose only**

Configure an S3 test service, health check, test bucket initialization, and backend endpoint/path-style variables. Production continues using real AWS configuration.

- [ ] **Step 2: Configure Nginx routes**

Route `/api/aws/` to the backend. Preserve `/api/v1/version`. Set administrative upload-init request limits low because bytes go directly to S3; do not retain the old 512 MB proxy requirement for multipart data.

- [ ] **Step 3: Write the smoke test**

The PowerShell script must log in, create/test storage config, create a project, create nested folders, multipart-upload a test fixture, create/publish a release, call the original version API, follow the download redirect, aggregate usage, calculate a bill, verify delete protection, then recycle and restore after offline/unlink.

- [ ] **Step 4: Run backend verification**

```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk-21'
mvn clean test
mvn -DskipTests package
```

Expected: all unit and integration tests PASS; executable JAR builds.

- [ ] **Step 5: Run frontend verification**

```powershell
npm ci
npm run test -- --run
npm run build
```

Expected: all tests PASS; production build succeeds without TypeScript errors.

- [ ] **Step 6: Run migration rehearsal on a production-like database copy**

Record row counts before and after, migrated release counts, unmatched legacy URLs, migration duration, and rollback rehearsal. Do not delete or rewrite `tb_version_config`.

- [ ] **Step 7: Run security verification**

Verify anonymous AWS administration is 401, cross-merchant access is 403, credentials are absent from API/log output, malicious file names cannot alter Object Keys, expired tokens fail, and published files cannot be deleted.

- [ ] **Step 8: Run performance verification**

Re-run the existing version endpoint load test with the release compatibility adapter enabled. Acceptance: at least 10,000 QPS for 60 seconds, error rate below 0.1%, and P99 below 100 ms in the documented production profile.

- [ ] **Step 9: Complete AI Factory reports**

Attach exact commands, timestamps, test counts, failures, fixes, security findings, migration evidence, rollback steps, and performance results. Only mark acceptance and release review approved after human sign-off.

- [ ] **Step 10: Commit**

```bash
git add docker-compose.yml docker-compose.prod.yml docker/nginx/nginx.conf backend/scripts/aws-file-center-smoke-test.ps1 .ai-factory/backend/developments/aws-file-center .ai-factory/release/aws-file-center-release-review.md
git commit -m "test: verify aws file center release"
```

---

## Execution Order and Review Gates

```text
Task 1: AI Factory approval gate
  ↓
Tasks 2–3: test foundation and real RuoYi authentication
  ↓ security review gate
Tasks 4–8: schema, storage, projects, file metadata, multipart uploads
  ↓ file-center acceptance gate
Tasks 9–10: release migration, compatibility adapter, download gateway
  ↓ compatibility and load-test gate
Tasks 11–12: usage, billing, reconciliation, recycle purge
  ↓ billing accuracy gate
Tasks 13–15: authenticated frontend, file manager, releases, bills
  ↓ UI acceptance gate
Task 16: end-to-end, migration, security, performance, rollback, release review
```

Each gate requires a clean focused test run, a clean full suite, and reviewer approval before the next phase begins.
