import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { createRequire } from 'node:module'
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import test from 'node:test'

// 在 Radio 根目录启动，所有依赖均由受测项目提供。
const requireRadio = createRequire(resolve('package.json'))
const Fastify = requireRadio('fastify')
const Database = requireRadio('better-sqlite3')
const load = path => import(pathToFileURL(resolve(path)))
const { openBridge } = await load('tools/feedbridge/bridge.mjs')
const { registerFeeds } = await load('apps/api/src/rss.ts')
const { buildApp } = await load('apps/api/src/app.ts')
const { createRepositories, createDatabaseClient } = await load('packages/db/src/index.ts')
const url = 'https://example.org/notes.xml'
const ownerId = process.env.OBSIDIAN_RADIO_OWNER_ID = randomUUID()

test('中文笔记 → RSS 全文预览 → 重启、更新、失败恢复与撤回', async t => {
  const dir = mkdtempSync(join(tmpdir(), 'hub-p1-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  const root = join(dir, '笔记库')
  const folder = join(root, '通勤')
  const note = join(folder, '随想.md')
  mkdirSync(folder, { recursive: true })
  writeFileSync(join(folder, '私密.md'), '#radio #private\nNEVER_EXPORT')
  const dbPath = join(dir, 'radio.sqlite')
  function snapshot(body) {
    writeFileSync(note, '#radio\n\n' + body)
    const bridge = openBridge(join(dir, 'state'))
    try {
      bridge.scan({root, folders: ['通勤']})
      const xml = bridge.feeds(url)['rss.xml']
      assert.ok(!xml.includes('NEVER_EXPORT'))
      return xml
    } finally { bridge.close() }
  }

  // 只替换下载器。每次请求重新打开数据库，不启动监听端口或 Worker。
  async function sync(action, xml) {
    const sqlite = new Database(dbPath)
    const app = Fastify()
    try {
      const repositories = createRepositories(createDatabaseClient(sqlite))
      registerFeeds(app, {repositories, ownerId}, async address => {
        assert.equal(address.href, url)
        if (!xml) throw Error('模拟离线')
        return xml
      })
      const result = await app.inject({method:'POST', url:'/settings/rss', payload:{action,url}})
      assert.equal(result.statusCode, xml ? 200 : 400)
      const feeds = (await app.inject({url:'/settings/rss'})).json()
      assert.equal(feeds.length, 1)
      return feeds[0]
    } finally {
      await app.close()
      sqlite.close()
    }
  }

  const body = '中文 & 知识\n' + '&<>'.repeat(8500) + '初版尾标'
  const original = snapshot(body)
  assert.ok(original.length > 100000)
  const first = await sync('add', original)
  assert.equal(first.stories.length, 1)
  const story = first.stories[0]
  assert.match(story.bridge, /^feedbridge-v1:/)
  assert.equal(story.summary, false)
  assert.ok(story.text.includes(body))
  const replay = await sync('refresh', snapshot(body))
  assert.deepEqual(replay.stories, first.stories)
  const edit = await sync('refresh', snapshot(body + '修订'))
  assert.equal(edit.stories.length, 1)
  const latest = edit.stories[0]
  assert.equal(latest.itemId, story.itemId)
  assert.notEqual(latest.id, story.id)
  assert.ok(latest.text.endsWith('修订'))
  const stale = await sync('refresh', original)
  assert.deepEqual(stale.stories, edit.stories)
  const offline = await sync('refresh', null)
  assert.equal(offline.failed, true)
  assert.deepEqual(offline.stories, edit.stories)

  const auth = {password:randomUUID(), secret:randomUUID()}
  const app = await buildApp({dbPath, auth, logger:false, vaultRoot:root, storageRoot:join(dir,'storage')})
  try {
    assert.equal((await app.inject({url:'/settings/rss'})).statusCode, 401)
    const login = await app.inject({method:'POST', url:'/auth/login', payload:{password:auth.password}})
    assert.equal(login.statusCode, 204)
    const headers = {cookie:'session=' + login.cookies[0].value}
    const current = (await app.inject({url:'/settings/rss', headers})).json()
    assert.deepEqual(current, [offline])
    const result = await app.inject({method:'POST', url:'/generate', headers,
      payload:{mode:'interactive', consent:'edge', storyId:latest.id}})
    assert.equal(result.statusCode, 409)
    assert.match(result.json().message, /FeedBridge/)
  } finally { await app.close() }
  const hidden = await sync('refresh', snapshot('#private\n撤销分享'))
  assert.ok(!hidden.failed)
  assert.deepEqual(hidden.stories, [])
})
