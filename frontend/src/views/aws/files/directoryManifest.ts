import { listDownloadLocations } from '@/api/aws/file'
import { getFolderStoragePath, listFolders } from '@/api/aws/folder'

export function displayDirectoryPath(storagePath: string) {
  return storagePath.replace(/^[^/]+\/(?=merchant\/)/, '')
}

export async function listDirectoryPaths(projectId: number, rootFolderId: number, rootPath: string, signal: AbortSignal) {
  const rows = ['类型\t文件名\tS3 路径\t版本号']
  const visited = new Set<number>()

  async function visit(folderId: number, knownPath?: string) {
    signal.throwIfAborted()
    if (visited.has(folderId)) return
    visited.add(folderId)

    const query = { projectId, folderId }
    const [path, { data: children }, { data: firstPage }] = await Promise.all([
      knownPath ?? getFolderStoragePath(projectId, folderId, signal).then(({ data }) => data),
      listFolders(projectId, folderId, signal),
      listDownloadLocations({ ...query, afterId: 0 }, signal),
    ])
    rows.push(`目录\t\t${displayDirectoryPath(path)}\t`)

    let result = firstPage
    for (;;) {
      for (const file of result.items) {
        rows.push(`文件\t${file.displayName}\ts3://${file.bucket}/${file.key}\t${file.versionId ?? ''}`)
      }
      if (result.nextAfterId == null) break
      result = (await listDownloadLocations({ ...query, afterId: result.nextAfterId }, signal)).data
    }

    for (const child of children) await visit(child.id)
  }

  await visit(rootFolderId, rootPath)
  return rows
}
