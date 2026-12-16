// Only use a disposable Radio instance. Never connect to a listening server.
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { existsSync, readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

process.env.TTS_PROVIDER = 'edge'
const { buildApp } = await import(pathToFileURL(resolve('apps/api/src/app.ts')))
const { dir, filename, content } = JSON.parse(readFileSync(0, 'utf8'))
const auth = { password: randomUUID(), secret: randomUUID() }
const options = { auth, logger: false, dbPath: resolve(dir, 'radio.sqlite'),
  storageRoot: resolve(dir, 'storage'), vaultRoot: resolve(dir, 'vault') }
const app = await buildApp(options)
try {
  const post = (url, payload, headers = {}) => app.inject({ method: 'POST', url, payload, headers })
  assert.equal((await post('/uploads', { filename, content })).statusCode, 401)
  const login = await post('/auth/login', { password: auth.password })
  assert.equal(login.statusCode, 204)
  const headers = { cookie: 'session=' + login.cookies[0].value }
  const upload = await post('/uploads', { filename, content, contentType: 'text/markdown' }, headers)
  assert.equal(upload.statusCode, 201)
  const payload = { mode: 'interactive', uploadIds: [upload.json().upload.id] }
  // 旧版没有服务商确认流程。新版必须先拒绝缺少授权的请求。
  if (existsSync('apps/api/src/routes/editor.ts')) {
    assert.equal((await post('/generate', payload, headers)).statusCode, 403)
    payload.consent = 'edge'
  }
  const job = await post('/generate', payload, headers)
  assert.equal(job.statusCode, 202)
  assert.equal(job.json().status, 'queued')
} finally {
  await app.close()
}
const reopened = await buildApp(options)
await reopened.close()
