import { describe, expect, it } from 'vitest'
import { createSHA256 } from 'hash-wasm'

// Keep this test separate from uploader UI tests: hash-wasm must not be mocked.
describe('real upload WebAssembly SHA-256', () => {
  it('initializes the actual module and hashes an empty file', async () => {
    const hasher = await createSHA256()
    hasher.init()
    expect(hasher.digest()).toBe('e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855')
  })

  it('hashes package bytes larger than 8 MiB in the uploaders 4 MiB chunks', async () => {
    const bytes = new Uint8Array(9 * 1024 * 1024 + 137)
    for (let index = 0; index < bytes.length; index++) bytes[index] = index % 251
    bytes.set([0x50, 0x4b, 0x03, 0x04])
    // Independently generated with Python hashlib for this exact byte sequence.
    const expected = '5cf00f6af56236c1d57cb09577843b8e9c4376b1dfd032c8fff8b2c0ca62f34e'
    const hasher = await createSHA256()
    hasher.init()
    for (let offset = 0; offset < bytes.length; offset += 4 * 1024 * 1024) {
      hasher.update(bytes.subarray(offset, offset + 4 * 1024 * 1024))
    }
    expect(hasher.digest()).toBe(expected)
  })
})
