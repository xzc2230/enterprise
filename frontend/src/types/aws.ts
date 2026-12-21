export type EnabledStatus = 'ENABLED' | 'DISABLED'
export type FileStatus = 'UPLOADING' | 'AVAILABLE' | 'RECYCLED' | 'DELETING' | 'DELETED' | 'FAILED'
export type FolderStatus = 'ACTIVE' | 'RECYCLED' | 'DELETED'

export interface ApiData<T> { data: T }
export interface PageData<T> { items: T[]; total: number }
export interface PageQuery { page?: number; pageSize?: number }

export interface AwsStorageConfig {
  id: number
  name: string
  region: string
  bucket: string
  endpoint?: string
  kmsKeyId?: string
  pathStyleAccess: boolean
  status: EnabledStatus
  credentialsConfigured: boolean
  accountId?: string
  provider: 'AWS_S3'
  destinationLocked: boolean
  disableAllowed: boolean
  cleanupPending: boolean
  lastTestTime?: string
  lastTestResult?: string
}

export interface StorageConfigInput {
  name: string
  region: string
  bucket: string
  provider: 'AWS_S3'
  endpoint?: string
  kmsKeyId?: string
  pathStyleAccess: boolean
  verifyCleanupAccess?: boolean
  status: EnabledStatus
  accessKey?: string
  secretKey?: string
}

export interface AwsProject {
  id: number
  merchantNo: string
  projectCode: string
  projectName: string
  storageConfigId: number
  currency: string
  status: EnabledStatus
  rootFolderId: number
  storageBindingLocked: boolean
  pendingCurrency?: string
  currencyEffectiveFrom?: string
}

export interface ProjectCreateInput {
  merchantNo: string
  projectCode: string
  projectName: string
  storageConfigId: number
  currency: string
  status: EnabledStatus
  currencyEffectiveFrom?: string
}

export interface ProjectUpdateInput {
  projectName: string
  status: EnabledStatus
  storageConfigId?: number
}

export interface ProjectCurrencyInput {
  projectName: string
  status: EnabledStatus
  currency: string
  currencyEffectiveFrom: string
}

export interface AwsFolder {
  id: number
  projectId: number
  parentId: number | null
  folderName: string
  depth: number
  status: FolderStatus
}

export interface UploadProgress {
  phase: 'UPLOADING' | 'CONFIRMING' | 'VERIFYING' | 'AVAILABLE' | 'FAILED' | 'ABORTING'
  method?: 'S3_NATIVE' | 'STREAM_SHA256' | 'S3_BATCH'
  startedAt?: string
  verificationStartedAt?: string
  updatedAt?: string
  elapsedSeconds?: number
  verifiedBytes?: number
  totalBytes?: number
  errorCode?: string
  jobId?: string
  slow?: boolean
}

export interface AwsFileObject {
  id: number
  projectId: number
  folderId: number
  displayName: string
  contentType: string | null
  extension?: string
  sizeBytes: number | null
  etag?: string
  objectVersionId?: string
  md5?: string
  sha256?: string
  status: FileStatus
  uploadProgress?: UploadProgress
  failureKind?: 'UPLOAD' | 'RECONCILIATION'
  recycledAt?: string
  purgeAfter?: string
}

export interface FileReference { releaseId: number; releaseNo: string; status: string; fileRole: string }
export interface AwsFileDetail extends AwsFileObject {
  storageConfigId: number
  region: string
  bucket: string
  references: FileReference[]
  downloadUrl?: string
}

export interface RecycleEntry {
  kind: 'FILE' | 'FOLDER'
  id: number
  projectId: number
  name: string
  recycledAt: string
  purgeAfter: string
  recycleBatchId: number
}

export type UploadInitiated =
  | { fileId: number; uploadId: string; partSizeBytes: number; mode?: undefined }
  | { fileId: number; uploadId: string; partSizeBytes: number; mode: 'PUT'; put: { url: string; headers: Record<string, string> } }
  | { fileId: number; uploadId?: undefined; partSizeBytes: number; mode: 'SKIPPED' }
export interface SignedPart { partNumber: number; url: string; expiresAt: string; attemptId: string }
export interface UploadObservation { attemptId: string; partNumber: number; outcome: 'SUCCEEDED' | 'FAILED' }

export interface AwsBillSummary {
  id: number
  projectId: number
  periodType: 'DAY' | 'MONTH'
  periodStart: string
  periodEnd: string
  currency: string
  status: 'OPEN' | 'CALCULATED' | 'FROZEN'
  totalAmount: string
  storageAmount: string
  requestAmount: string
  transferAmount: string
  calculatedAt?: string
  estimate: boolean
  disclaimer: string
}

export type ReleaseStatus = 'DRAFT' | 'PUBLISHED' | 'OFFLINE'
export type FileRole = 'PACKAGE' | 'MANIFEST' | 'RESOURCE' | 'ATTACHMENT'
export type BillStatus = 'OPEN' | 'CALCULATED' | 'FROZEN'
export type BillingItem = 'STORAGE_GB_DAY' | 'UPLOAD_REQUEST' | 'DOWNLOAD_REQUEST' | 'DOWNLOAD_GB'

export interface ReleaseFileInput {
  fileId: number
  fileRole: FileRole
  sortOrder: number
  requiredFlag: boolean
}

export interface AwsReleaseInput {
  projectId: number
  platform: string
  channel: string
  releaseType: 'package' | 'hot'
  version: string
  minVersion?: string
  forceUpdate: boolean
  redirectToStore: boolean
  title?: string
  content?: string
  files: ReleaseFileInput[]
}

export interface AwsRelease extends AwsReleaseInput {
  id: number
  releaseId?: number
  releaseNo: string
  status: ReleaseStatus
  publishTime?: string
}

export interface AwsBillLine {
  item: BillingItem
  rawQuantity: string
  unit: string
  unitSize: string
  unitPrice: string
  amount: string
  priceRuleId: number
}

export interface AwsBillDetails {
  billId: number
  currency: string
  items: AwsBillLine[]
  estimate: true
  disclaimer: string
}

export interface BillPage extends PageData<AwsBillSummary> {
  estimate: true
  disclaimer: string
}
