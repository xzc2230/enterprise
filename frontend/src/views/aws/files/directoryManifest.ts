import { listFiles } from '@/api/aws/file'
import { getFolderStoragePath, listFolders } from '@/api/aws/folder'

const PAGE_SIZE = 100

export async function listDirectoryPaths(projectId: number, rootFolderId: number, rootPath: string, signal: AbortSignal) {
  const paths = new Set<string>()
  const visited = new Set<number>()

  async function visit(folderId: number, knownPath?: string) {
    signal.throwIfAborted()
    if (visited.has(folderId)) return
    visited.add(folderId)

    const query = { projectId, folderId, pageSize: PAGE_SIZE }
    const [path, { data: children }, { data: firstPage }] = await Promise.all([
      knownPath ?? getFolderStoragePath(projectId, folderId, signal).then(({ data }) => data),
      listFolders(projectId, folderId, signal),
      listFiles({ ...query, page: 1 }, signal),
    ])
    paths.add(path)

    let result = firstPage
    let read = 0
    for (let page = 1; ; page++) {
      for (const file of result.items) paths.add(path + file.displayName)
      read += result.items.length
      if (result.items.length === 0 || read >= result.total) break
      result = (await listFiles({ ...query, page: page + 1 }, signal)).data
    }

    for (const child of children) await visit(child.id)
  }

  await visit(rootFolderId, rootPath)
  return [...paths]
}
