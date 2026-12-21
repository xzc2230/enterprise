import { isAxiosError } from 'axios'
import { createFolder, listFolders } from '@/api/aws/folder'

export interface UploadDirectory {
  name: string
  files: File[]
  children: Map<string, UploadDirectory>
}

export interface UploadDirectoryHandle {
  kind: 'directory'
  name: string
  values(): AsyncIterable<UploadDirectoryHandle | { kind: 'file'; getFile(): Promise<File> }>
}

function localDirectory(name: string): UploadDirectory {
  if (!name || name === '.' || name === '..' || name.includes('/') || name.includes('\\')) {
    throw new Error('无法识别目录路径，请重新选择文件夹')
  }
  return { name, files: [], children: new Map() }
}

export function selectedDirectories(files: Iterable<File>): UploadDirectory[] {
  const roots = new Map<string, UploadDirectory>()
  for (const file of files) {
    const segments = file.webkitRelativePath.split('/')
    if (segments.length < 2 || segments.pop() !== file.name) {
      throw new Error('无法识别目录路径，请重新选择文件夹')
    }
    let children = roots
    let directory: UploadDirectory | undefined
    for (const name of segments) {
      directory = children.get(name) ?? localDirectory(name)
      children.set(name, directory)
      children = directory.children
    }
    directory!.files.push(file)
  }
  return [...roots.values()]
}

export async function readDirectory(handle: UploadDirectoryHandle, signal: AbortSignal): Promise<UploadDirectory> {
  const directory = localDirectory(handle.name)
  for await (const entry of handle.values()) {
    signal.throwIfAborted()
    if (entry.kind === 'directory') {
      directory.children.set(entry.name, await readDirectory(entry, signal))
    } else {
      directory.files.push(await entry.getFile())
    }
  }
  return directory
}

export async function prepareDirectoryUploads(
  directories: Iterable<UploadDirectory>,
  projectId: number,
  folderId: number,
  signal: AbortSignal,
  onReady: (directory: UploadDirectory, folderId: number, path: string) => void,
  onFailure: (path: string, error: unknown) => void
): Promise<void> {
  async function visit(children: Iterable<UploadDirectory>, parentId: number, prefix: string) {
    signal.throwIfAborted()
    const existing = (await listFolders(projectId, parentId, signal)).data
    const folderIds = new Map(existing.map(folder => [folder.folderName, folder.id]))
    for (const child of children) {
      signal.throwIfAborted()
      const path = prefix + child.name + '/'
      try {
        let destination = folderIds.get(child.name)
        if (destination === undefined) {
          try {
            destination = (await createFolder({ projectId, parentId, folderName: child.name }, signal, true)).data.id
          } catch (error) {
            signal.throwIfAborted()
            // Another upload can create this directory after the initial listing.
            if (!(error instanceof Error) || !isAxiosError(error.cause) || error.cause.response?.status !== 409) throw error
            const refreshed = (await listFolders(projectId, parentId, signal)).data
            destination = refreshed.find(folder => folder.folderName === child.name)?.id
            if (destination === undefined) throw error
          }
        }
        signal.throwIfAborted()
        onReady(child, destination, path)
        if (child.children.size) await visit(child.children.values(), destination, path)
      } catch (error) {
        signal.throwIfAborted()
        onFailure(path, error)
      }
    }
  }
  await visit(directories, folderId, '')
}
