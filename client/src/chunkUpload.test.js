import { test, beforeEach, afterEach } from 'node:test'
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { uploadVideoInChunks } from './chunkUpload.js'

const originalFetch = globalThis.fetch
const originalStorage = globalThis.localStorage
let storage

beforeEach(() => {
  storage = new Map()
  globalThis.localStorage = {
    getItem: key => storage.get(key) ?? null,
    setItem: (key, value) => storage.set(key, String(value)),
    removeItem: key => storage.delete(key)
  }
})
afterEach(() => {
  globalThis.fetch = originalFetch
  if (originalStorage === undefined) delete globalThis.localStorage
  else globalThis.localStorage = originalStorage
})

function file(bytes) {
  return Object.assign(new Blob([bytes]), { name: 'lesson.mp4', lastModified: 1 })
}
function response(data, status = 200) {
  return Response.json({ code: status === 200 ? 0 : status, message: 'retry', data }, { status })
}

test('declares file size and sends a verifiable SHA-256 for each chunk', async () => {
  const bytes = new Uint8Array([1, 2, 3])
  let chunks = 0
  globalThis.fetch = async (url, options) => {
    if (url.startsWith('/media/init-upload')) {
      const params = new URL(url, 'http://localhost').searchParams
      assert.equal(params.get('totalBytes'), '3')
      assert.equal(params.get('totalChunks'), '1')
      return response('session-1')
    }
    if (url === '/media/upload-chunk') {
      chunks++
      assert.equal(options.body.get('uploadId'), 'session-1')
      assert.equal(options.body.get('sha256'), createHash('sha256').update(bytes).digest('hex'))
      assert.deepEqual(new Uint8Array(await options.body.get('file').arrayBuffer()), bytes)
      return response(null)
    }
    return response({ id: 7 })
  }
  assert.deepEqual(await uploadVideoInChunks(file(bytes)), { id: 7 })
  assert.equal(chunks, 1)
  assert.equal(storage.size, 0)
})

test('resumes an existing upload and sends only missing chunks', async () => {
  const video = file(new Uint8Array(5 * 1024 * 1024 + 3))
  storage.set(`upload:${video.name}:${video.size}:${video.lastModified}`, 'session-1')
  const indexes = []
  globalThis.fetch = async (url, options) => {
    if (url.startsWith('/media/upload-status')) return response([0])
    assert.ok(!url.startsWith('/media/init-upload'), 'must reuse the original session')
    if (url === '/media/upload-chunk') {
      indexes.push(options.body.get('chunkIndex'))
      assert.equal(options.body.get('file').size, 3)
      return response(null)
    }
    return response({ id: 7 })
  }
  await uploadVideoInChunks(video)
  assert.deepEqual(indexes, ['1'])
})

test('retries a transient chunk-lock conflict without discarding resume state', async () => {
  let attempts = 0
  globalThis.fetch = async (url) => {
    if (url.startsWith('/media/init-upload')) return response('session-1')
    if (url === '/media/upload-chunk') return ++attempts === 1 ? response(null, 409) : response(null)
    return response({ id: 7 })
  }
  await uploadVideoInChunks(file(new Uint8Array([1])))
  assert.equal(attempts, 2)
})
