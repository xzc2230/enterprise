import { describe, expect, it } from 'vitest'
import { localFileCenterDestination } from './localFileCenter'

describe('local file center entry', () => {
  it('carries the selected project, folder and ZIP task to the upload origin', () => {
    const destination = localFileCenterDestination({ hostname: '127.0.0.1', port: '15173' },
      '/aws/files?projectId=1&folderId=77&folderTrail=12.77&zipTaskId=task&other=value')
    expect(destination).toBe('http://127.0.0.1:5173/aws/files?projectId=1&folderId=77&folderTrail=12.77&zipTaskId=task')
  })

  it('leaves the upload origin and remote hosts alone', () => {
    expect(localFileCenterDestination({ hostname: '127.0.0.1', port: '5173' }, '/aws/files')).toBeUndefined()
    expect(localFileCenterDestination({ hostname: 'files.example.com', port: '15173' }, '/aws/files')).toBeUndefined()
  })
})
