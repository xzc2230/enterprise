export function localFileCenterDestination(location: Pick<Location, 'hostname' | 'port'>, fullPath: string) {
  if (!['127.0.0.1', 'localhost'].includes(location.hostname) || location.port !== '15173') return
  const source = new URL(fullPath, 'http://127.0.0.1:15173')
  const destination = new URL('/aws/files', 'http://127.0.0.1:5173')
  for (const name of ['projectId', 'folderId', 'folderTrail', 'zipTaskId']) {
    const value = source.searchParams.get(name)
    if (value) destination.searchParams.set(name, value)
  }
  return destination.href
}
