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

export interface UploadInitiated { fileId: number; uploadId: string; partSizeBytes: number }
export interface SignedPart { partNumber: number; url: string; expiresAt: string; attemptId: string }
export interface UploadObservation { attemptId: string; partNumber: number; outcome: 'SUCCEEDED' | 'FAILED' }

export interface AwsBillSummary {
  id: number
  projectId: number
  periodType: 'DAY' | 'MONTH'
  periodStart: string
  periodEnd: string
  currency: string
  status: string
  totalAmount: string
  storageAmount: string
  requestAmount: string
  transferAmount: string
  estimate: boolean
  disclaimer: string
}
