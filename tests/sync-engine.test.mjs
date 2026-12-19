import fs from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import { afterEach, describe, expect, it } from 'vitest'
import { createAutomaticBackupStore } from '../src/main/automaticBackup.js'
import { createSyncClient, normalizeServerUrl } from '../src/main/sync/syncClient.js'
import { createSyncEngine } from '../src/main/sync/syncEngine.js'
import { createSyncStore } from '../src/main/sync/syncStore.js'
import { mergeMetadata, mergeSections, resolveDayEntryConflict, resolveNoteConflict } from '../src/main/sync/conflictMerge.js'
import { openSyncDatabase } from '../sync-server/src/db.js'
import { createSyncHttpServer } from '../sync-server/src/server.js'

const tempDirs = []
const servers = []

async function makeTempDir(prefix) {
  const dir = await fs.mkdtemp(path.join(os.tmpdir(), prefix))
  tempDirs.push(dir)
  return dir
}

async function startLiveSyncServer() {
  const db = openSyncDatabase(':memory:')
  const { server, service } = createSyncHttpServer({
    db,
    config: {
      sessionTtlDays: 90,
      maxBodyBytes: 4 * 1024 * 1024,
      authRateLimitWindowMs: 60_000,
      authRateLimitMax: 100,
      trustProxy: false
    }
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
  const { port } = server.address()
  servers.push({ server, db })
  return { serverUrl: `http://127.0.0.1:${port}`, service, db }
}

const makeDoc = (text) => JSON.stringify({
  type: 'doc',
  content: [{ type: 'paragraph', content: [{ type: 'text', text }] }]
})

afterEach(async () => {
  while (servers.length > 0) {
    const { server, db } = servers.pop()
    await new Promise(resolve => server.close(resolve))
    db.close()
  }
  while (tempDirs.length > 0) {
    await fs.rm(tempDirs.pop(), { recursive: true, force: true })
  }
})

describe('sync client URL validation', () => {
  it('accepts http/https and rejects unsafe protocols', () => {
    expect(normalizeServerUrl('http://1.2.3.4:8787/')).toBe('http://1.2.3.4:8787')
    expect(normalizeServerUrl('https://sync.example.com/tessera/')).toBe('https://sync.example.com/tessera')
    expect(() => normalizeServerUrl('file:///etc/passwd')).toThrow()
    expect(() => normalizeServerUrl('ftp://example.com')).toThrow()
    expect(() => normalizeServerUrl('')).toThrow()
  })
})

describe('conflict merge rules', () => {
  it('union-merges sections and metadata without losing items from either device', () => {
    const mergedSections = mergeSections(
      [{ id: 'diary', name: '日记', type: 'text', order: 0 }, { id: 'localOnly', name: '本地版块', type: 'number', order: 1 }],
      [{ id: 'diary', name: '每日日记', type: 'text', order: 0 }, { id: 'remoteOnly', name: '手机版块', type: 'number', order: 1 }]
    )
    expect(mergedSections.map(s => s.id)).toEqual(['diary', 'remoteOnly', 'localOnly'])
    expect(mergedSections[0].name).toBe('每日日记')

    const mergedMeta = mergeMetadata(
      { countdowns: [{ id: 1, name: '考试' }], analytics: [{ id: 'a1' }], favorites: [{ date: '2026-12-19', sectionId: 'diary', addedAt: 't1' }] },
      { countdowns: [{ id: 2, name: '旅行' }], analytics: [{ id: 'a2' }], favorites: [{ date: '2026-12-18', sectionId: 'diary', addedAt: 't2' }] }
    )
    expect(mergedMeta.countdowns.map(c => c.id)).toEqual([2, 1])
    expect(mergedMeta.analytics.map(a => a.id)).toEqual(['a2', 'a1'])
    expect(mergedMeta.favorites).toHaveLength(2)
  })

  it('preserves losing text entry and losing note as conflict copy notes, while numbers use LWW', () => {
    const dayRes = resolveDayEntryConflict({
      date: '2026-12-19',
      sectionId: 'diary',
      section: { id: 'diary', name: '日记', type: 'text' },
      localEntry: { value: makeDoc('Windows 写的日记'), updatedAt: '2026-12-19T10:00:00.000Z' },
      remotePayload: { value: makeDoc('手机端写的日记'), updatedAt: '2026-12-19T10:05:00.000Z' },
      remoteDeleted: false
    })
    expect(dayRes.winner).toBe('remote')
    expect(dayRes.conflictNote).not.toBeNull()
    expect(dayRes.conflictNote.title).toContain('同步冲突副本')
    expect(dayRes.conflictNote.dateLink).toEqual({ type: 'single', start: '2026-12-19', end: '2026-12-19' })
    expect(JSON.stringify(dayRes.conflictNote.content)).toContain('Windows 写的日记')

    const numRes = resolveDayEntryConflict({
      date: '2026-12-19',
      sectionId: 'running',
      section: { id: 'running', name: '跑步', type: 'number' },
      localEntry: { value: '3000', updatedAt: '2026-12-19T10:00:00.000Z' },
      remotePayload: { value: '5000', updatedAt: '2026-12-19T10:05:00.000Z' },
      remoteDeleted: false
    })
    expect(numRes.winner).toBe('remote')
    expect(numRes.payload.value).toBe('5000')
    expect(numRes.conflictNote).toBeNull()

    const noteRes = resolveNoteConflict({
      localNote: { id: 'n1', title: '读书笔记', content: JSON.parse(makeDoc('本地版本')), updatedAt: '2026-12-19T12:00:00.000Z' },
      remoteNote: { id: 'n1', title: '读书笔记', content: JSON.parse(makeDoc('远端版本')), updatedAt: '2026-12-19T11:00:00.000Z' },
      remoteDeleted: false
    })
    expect(noteRes.winner).toBe('local')
    expect(noteRes.conflictNote.title).toBe('读书笔记（同步冲突副本）')
    expect(noteRes.conflictNote.id).not.toBe('n1')
    expect(JSON.stringify(noteRes.conflictNote.content)).toContain('远端版本')
  })
})

describe('end-to-end Windows sync engine against live sync-server', () => {
  it('makes zero network calls when signed out', async () => {
    const userData = await makeTempDir('tessera-ud-')
    const dataDir = await makeTempDir('tessera-data-')
    let fetchCalls = 0
    const syncClient = createSyncClient({
      fetchImpl: () => {
        fetchCalls += 1
        throw new Error('should not fetch')
      }
    })
    const syncStore = createSyncStore(userData)
    const backup = createAutomaticBackupStore(dataDir)
    const engine = createSyncEngine({
      getDataDir: () => dataDir,
      getBackupStore: () => backup,
      syncStore,
      syncClient
    })

    const res = await engine.syncNow()
    expect(res.skipped).toBe(true)
    expect(fetchCalls).toBe(0)
  })

  it('syncs two devices bidirectionally, merges different sections on the same day, and creates synced conflict copies on same-section edits', async () => {
    const { serverUrl, service } = await startLiveSyncServer()
    const invite = service.createInvite({ label: 'DualTest' })
    const client = createSyncClient()

    const reg = await client.register(serverUrl, {
      inviteCode: invite.code,
      username: 'tester',
      password: 'password123',
      deviceId: 'win-device-1',
      deviceName: 'Win1',
      platform: 'windows'
    })
    const login2 = await client.login(serverUrl, {
      username: 'tester',
      password: 'password123',
      deviceId: 'and-device-2',
      deviceName: 'Android2',
      platform: 'android'
    })

    const setupDevice = async (token, deviceId) => {
      const userData = await makeTempDir(`tessera-ud-${deviceId}-`)
      const dataDir = await makeTempDir(`tessera-data-${deviceId}-`)
      const store = createSyncStore(userData)
      store.saveAccount({ serverUrl, username: 'tester', userId: reg.user.id, token, deviceId })
      const backup = createAutomaticBackupStore(dataDir)
      const appliedEvents = []
      const engine = createSyncEngine({
        getDataDir: () => dataDir,
        getBackupStore: () => backup,
        syncStore: store,
        syncClient: client,
        onRemoteApplied: evt => appliedEvents.push(evt)
      })
      return { dataDir, backup, store, engine, appliedEvents }
    }

    const devA = await setupDevice(reg.token, 'win-device-1')
    const devB = await setupDevice(login2.token, 'and-device-2')

    // Device A writes sections + today's diary + a note.
    await devA.backup.write('sections.json', JSON.stringify([
      { id: 'diary', name: '日记', type: 'text', unit: '', resident: true, order: 0 },
      { id: 'running', name: '跑步[m]', type: 'number', unit: 'm', resident: false, order: 1 }
    ], null, 2))
    await devA.backup.write('2026/12/19.json', JSON.stringify({
      diary: { value: makeDoc('初始日记'), updatedAt: '2026-12-19T08:00:00.000Z' }
    }, null, 2))
    await devA.backup.write('notes/n1.json', JSON.stringify({
      id: 'n1',
      title: '长期计划',
      content: JSON.parse(makeDoc('第一行')),
      createdAt: '2026-12-19T08:00:00.000Z',
      updatedAt: '2026-12-19T08:00:00.000Z',
      pinned: true,
      archived: false,
      fontSize: 14,
      dateLink: null
    }, null, 2))

    const syncA1 = await devA.engine.syncNow()
    expect(syncA1.ok).toBe(true)
    expect(syncA1.pushedCount).toBe(3)

    // Device B pulls everything cleanly.
    const syncB1 = await devB.engine.syncNow()
    expect(syncB1.ok).toBe(true)
    expect(syncB1.pulledCount).toBe(3)
    const dayB1 = JSON.parse(await fs.readFile(path.join(devB.dataDir, '2026/12/19.json'), 'utf8'))
    expect(dayB1.diary.value).toBe(makeDoc('初始日记'))
    const notesIndexB = JSON.parse(await fs.readFile(path.join(devB.dataDir, 'notes/index.json'), 'utf8'))
    expect(notesIndexB).toHaveLength(1)
    expect(notesIndexB[0].title).toBe('长期计划')

    // Offline non-conflicting same-day edits: A edits diary, B adds running number.
    await devA.backup.write('2026/12/19.json', JSON.stringify({
      diary: { value: makeDoc('A 更新了日记'), updatedAt: '2026-12-19T09:00:00.000Z' }
    }, null, 2))
    await devB.backup.write('2026/12/19.json', JSON.stringify({
      diary: { value: makeDoc('初始日记'), updatedAt: '2026-12-19T08:00:00.000Z' },
      running: { value: '5200', updatedAt: '2026-12-19T09:05:00.000Z' }
    }, null, 2))

    expect((await devA.engine.syncNow()).ok).toBe(true)
    expect((await devB.engine.syncNow()).ok).toBe(true)
    expect((await devA.engine.syncNow()).ok).toBe(true)

    const mergedDayA = JSON.parse(await fs.readFile(path.join(devA.dataDir, '2026/12/19.json'), 'utf8'))
    const mergedDayB = JSON.parse(await fs.readFile(path.join(devB.dataDir, '2026/12/19.json'), 'utf8'))
    expect(mergedDayA.diary.value).toBe(makeDoc('A 更新了日记'))
    expect(mergedDayA.running.value).toBe('5200')
    expect(mergedDayB).toEqual(mergedDayA)

    // True concurrent conflict: both A and B edit diary offline!
    await devA.backup.write('2026/12/19.json', JSON.stringify({
      ...mergedDayA,
      diary: { value: makeDoc('电脑离线修改'), updatedAt: '2026-12-19T10:00:00.000Z' }
    }, null, 2))
    await devB.backup.write('2026/12/19.json', JSON.stringify({
      ...mergedDayB,
      diary: { value: makeDoc('手机离线修改（更新）'), updatedAt: '2026-12-19T10:10:00.000Z' }
    }, null, 2))

    expect((await devA.engine.syncNow()).ok).toBe(true)
    const syncBConflict = await devB.engine.syncNow()
    expect(syncBConflict.ok).toBe(true)
    expect(syncBConflict.conflictNotes).toHaveLength(1)
    expect(syncBConflict.conflictNotes[0]).toContain('同步冲突副本')

    // Sync A again: A receives the newer diary AND the conflict copy note!
    const syncAFinal = await devA.engine.syncNow()
    expect(syncAFinal.ok).toBe(true)

    const finalDayA = JSON.parse(await fs.readFile(path.join(devA.dataDir, '2026/12/19.json'), 'utf8'))
    expect(finalDayA.diary.value).toBe(makeDoc('手机离线修改（更新）'))
    const finalNotesIndexA = JSON.parse(await fs.readFile(path.join(devA.dataDir, 'notes/index.json'), 'utf8'))
    expect(finalNotesIndexA.some(n => n.title.includes('同步冲突副本'))).toBe(true)
    const conflictMeta = finalNotesIndexA.find(n => n.title.includes('同步冲突副本'))
    const conflictNoteContent = await fs.readFile(path.join(devA.dataDir, `notes/${conflictMeta.id}.json`), 'utf8')
    expect(conflictNoteContent).toContain('电脑离线修改')
  })

  it('aborts sync on corrupt local JSON instead of deleting cloud data, cleans .bak on logout, and handles server rewind safely', async () => {
    const { serverUrl, service, db } = await startLiveSyncServer()
    const invite = service.createInvite({ label: 'Safety' })
    const client = createSyncClient()
    const reg = await client.register(serverUrl, {
      inviteCode: invite.code,
      username: 'safetyuser',
      password: 'password123',
      deviceId: 'win-safe',
      deviceName: 'WinSafe',
      platform: 'windows'
    })

    const userData = await makeTempDir('tessera-ud-safe-')
    const dataDir = await makeTempDir('tessera-data-safe-')
    const store = createSyncStore(userData)
    store.saveAccount({ serverUrl, username: 'safetyuser', userId: reg.user.id, token: reg.token, deviceId: 'win-safe' })
    const backup = createAutomaticBackupStore(dataDir)
    const engine = createSyncEngine({
      getDataDir: () => dataDir,
      getBackupStore: () => backup,
      syncStore: store,
      syncClient: client
    })

    await backup.write('2026/12/19.json', JSON.stringify({
      diary: { value: makeDoc('重要记录'), updatedAt: '2026-12-19T10:00:00.000Z' }
    }, null, 2))
    expect((await engine.syncNow()).ok).toBe(true)

    // Corrupt local file on disk — sync MUST fail safely and NEVER delete cloud entry.
    await fs.writeFile(path.join(dataDir, '2026/12/19.json'), '{corrupt json', 'utf8')
    const failedSync = await engine.syncNow()
    expect(failedSync.ok).toBe(false)
    const cloudStillIntact = await client.pullChanges(serverUrl, reg.token, { since: 0 })
    expect(cloudStillIntact.items.find(i => i.entityId === 'day:2026-12-19:diary')?.deleted).toBe(false)

    // Restore local file with newer content, then simulate server DB rollback (latest_rev rewound to 0).
    await fs.writeFile(path.join(dataDir, '2026/12/19.json'), JSON.stringify({
      diary: { value: makeDoc('本地最新内容'), updatedAt: '2026-12-19T12:00:00.000Z' }
    }, null, 2), 'utf8')
    db.exec('DELETE FROM entities; UPDATE users SET latest_rev = 0;')

    const afterRewind = await engine.syncNow()
    expect(afterRewind.ok).toBe(true)
    expect(afterRewind.pushedCount).toBe(1)
    const reuploaded = await client.pullChanges(serverUrl, reg.token, { since: 0 })
    expect(reuploaded.items[0].payload.value).toBe(makeDoc('本地最新内容'))

    // Clear session MUST remove any .bak file so token does not linger on disk.
    store.clearSession()
    const accountFile = await fs.readFile(path.join(userData, 'sync-account.json'), 'utf8')
    expect(accountFile).not.toContain(reg.token)
    await expect(fs.access(path.join(userData, 'sync-account.json.bak'))).rejects.toThrow()
  })

  it.skipIf(process.env.RUN_ANDROID_CROSS_TEST !== '1')(
    'completes lossless live Windows <-> sync-server <-> Kotlin Android round-trip with zero ping-pong',
    async () => {
      const { spawn } = await import('node:child_process')
      const { serverUrl, service } = await startLiveSyncServer()
      const invite = service.createInvite({ label: 'CrossPlatform' })
      const client = createSyncClient()
      const reg = await client.register(serverUrl, {
        inviteCode: invite.code,
        username: 'crossuser',
        password: 'Password1234',
        deviceId: 'win-cross-e2e',
        deviceName: 'WindowsE2E',
        platform: 'windows'
      })

      const winUserData = await makeTempDir('tessera-ud-cross-')
      const winDataDir = await makeTempDir('tessera-data-cross-')
      const winStore = createSyncStore(winUserData)
      winStore.saveAccount({
        serverUrl,
        username: 'crossuser',
        userId: reg.user.id,
        token: reg.token,
        deviceId: 'win-cross-e2e'
      })
      const backup = createAutomaticBackupStore(winDataDir)
      const winEngine = createSyncEngine({
        getDataDir: () => winDataDir,
        getBackupStore: () => backup,
        syncStore: winStore,
        syncClient: client
      })

      await backup.write('sections.json', JSON.stringify([
        { id: 'diary', name: '日记', type: 'text', unit: '', resident: true, order: 0 },
        { id: 'running', name: '今日跑步[m]', type: 'number', unit: 'm', resident: false, order: 1, color: '#5b8cff' }
      ], null, 2))
      await backup.write('metadata.json', JSON.stringify({
        countdowns: [{ id: 1, name: '妈妈生日', date: '1965-12-25', color: '#f472b6', repeat: { unit: 'year', every: 1 } }],
        analytics: [{ id: 'c1', title: '跑步', type: 'line' }],
        favorites: []
      }, null, 2))
      const desktopRichDoc = {
        type: 'doc',
        content: [
          { type: 'heading', attrs: { level: 2 }, content: [{ type: 'text', text: 'Windows 富文本标题' }] },
          {
            type: 'table',
            content: [{
              type: 'tableRow',
              content: [{
                type: 'tableHeader',
                content: [{ type: 'paragraph', content: [{ type: 'text', text: '列A' }] }]
              }]
            }]
          },
          {
            type: 'paragraph',
            content: [{ type: 'text', text: '本地照片', marks: [{ type: 'link', attrs: { href: 'file:///C:/photos/a.jpg' } }] }]
          }
        ]
      }
      await backup.write('2026/12/19.json', JSON.stringify({
        diary: { value: JSON.stringify(desktopRichDoc), updatedAt: '2026-12-19T08:00:00.000Z' }
      }, null, 2))

      const winPush = await winEngine.syncNow()
      expect(winPush.ok).toBe(true)
      expect(winPush.pushedCount).toBe(3)

      const gradleResult = await new Promise((resolve, reject) => {
        const child = spawn(
          'gradle',
          ['testDebugUnitTest', 'assembleDebug', '--no-daemon', '--rerun-tasks'],
          {
            cwd: path.resolve('android'),
            env: {
              ...process.env,
              ANDROID_HOME: process.env.ANDROID_HOME || '/opt/android-sdk',
              TESSERA_LIVE_SYNC_URL: serverUrl,
              TESSERA_LIVE_SYNC_USER: 'crossuser',
              TESSERA_LIVE_SYNC_PASS: 'Password1234'
            }
          }
        )
        let stdout = ''
        let stderr = ''
        child.stdout.on('data', chunk => { stdout += chunk.toString() })
        child.stderr.on('data', chunk => { stderr += chunk.toString() })
        child.on('error', reject)
        child.on('close', code => resolve({ code, stdout, stderr }))
      })
      expect(gradleResult.code, gradleResult.stderr || gradleResult.stdout).toBe(0)

      const winPull = await winEngine.syncNow()
      expect(winPull.ok).toBe(true)
      expect(winPull.pulledCount).toBe(2)
      expect(winPull.pushedCount).toBe(0)
      expect(winPull.conflictNotes).toHaveLength(0)

      const finalDay = JSON.parse(await fs.readFile(path.join(winDataDir, '2026/12/19.json'), 'utf8'))
      expect(finalDay.running.value).toBe('5600')
      const finalDiaryDoc = JSON.parse(finalDay.diary.value)
      expect(finalDiaryDoc.content).toHaveLength(4)
      expect(finalDiaryDoc.content[0].type).toBe('heading')
      expect(finalDiaryDoc.content[1].type).toBe('table')
      expect(finalDiaryDoc.content[2].content[0].marks[0].attrs.href).toBe('file:///C:/photos/a.jpg')
      expect(finalDiaryDoc.content[3].content[0].text).toBe('来自安卓手机的无损追加段落')

      // Confirm 100% convergence with zero ping-pong on next sync.
      const winConverged = await winEngine.syncNow()
      expect(winConverged.ok).toBe(true)
      expect(winConverged.pulledCount).toBe(0)
      expect(winConverged.pushedCount).toBe(0)
    },
    240_000
  )
})

