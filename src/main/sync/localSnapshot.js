import fs from 'node:fs/promises'
import path from 'node:path'
import { resolveSafePath } from '../security.js'
import { computeEntityContentHash } from './syncHash.js'

const DAY_ENTITY_RE = /^day:(\d{4})-(\d{2})-(\d{2}):([a-zA-Z0-9_-]{1,128})$/
const NOTE_ENTITY_RE = /^note:([a-zA-Z0-9_-]{1,128})$/
const WINDOWS_RESERVED_RE = /^(con|prn|aux|nul|com[0-9]|lpt[0-9])$/i
const PROTOTYPE_KEYS = new Set(['__proto__', 'constructor', 'prototype'])
const FALLBACK_EPOCH = '1970-01-01T00:00:00.000Z'

function isValidCalendarDate(yearStr, monthStr, dayStr) {
  const year = Number(yearStr)
  const month = Number(monthStr)
  const day = Number(dayStr)
  const date = new Date(Date.UTC(year, month - 1, day))
  return date.getUTCFullYear() === year && date.getUTCMonth() === month - 1 && date.getUTCDate() === day
}

export function parseEntityId(entityId) {
  if (typeof entityId !== 'string') return null
  if (entityId === 'sections') return { entityType: 'sections' }
  if (entityId === 'metadata') return { entityType: 'metadata' }
  const dayMatch = DAY_ENTITY_RE.exec(entityId)
  if (
    dayMatch &&
    isValidCalendarDate(dayMatch[1], dayMatch[2], dayMatch[3]) &&
    !WINDOWS_RESERVED_RE.test(dayMatch[4]) &&
    !PROTOTYPE_KEYS.has(dayMatch[4])
  ) {
    const [, year, month, day, sectionId] = dayMatch
    return {
      entityType: 'day_entry',
      date: `${year}-${month}-${day}`,
      filePath: `${year}/${month}/${day}.json`,
      sectionId
    }
  }
  const noteMatch = NOTE_ENTITY_RE.exec(entityId)
  if (
    noteMatch &&
    noteMatch[1].toLowerCase() !== 'index' &&
    !WINDOWS_RESERVED_RE.test(noteMatch[1]) &&
    !PROTOTYPE_KEYS.has(noteMatch[1])
  ) {
    return {
      entityType: 'note',
      noteId: noteMatch[1],
      filePath: `notes/${noteMatch[1]}.json`
    }
  }
  return null
}

function isEmptyEntryValue(value) {
  if (value === undefined || value === null) return true
  const text = String(value).trim()
  if (text === '') return true
  if (text.startsWith('{') && text.endsWith('}')) {
    try {
      const doc = JSON.parse(text)
      if (doc && doc.type === 'doc') {
        const stack = [doc]
        while (stack.length > 0) {
          const node = stack.pop()
          if (!node || typeof node !== 'object') continue
          if (node.type === 'text' && typeof node.text === 'string' && node.text.trim() !== '') return false
          if (Array.isArray(node.content)) {
            for (const child of node.content) stack.push(child)
          }
        }
        return true
      }
    } catch {
      return false
    }
  }
  return false
}

// Strict read: distinguishes ENOENT ("file does not exist") from I/O errors or corrupt JSON so a
// locked or damaged local file is NEVER mistaken for a deletion that would wipe cloud data.
async function readJsonStrict(dataDir, relativePath) {
  const full = resolveSafePath(dataDir, relativePath)
  let raw
  let stat
  try {
    raw = await fs.readFile(full, 'utf8')
    stat = await fs.stat(full)
  } catch (error) {
    if (error.code === 'ENOENT') return { exists: false, data: null, mtimeIso: FALLBACK_EPOCH }
    throw new Error(`无法读取本地文件 ${relativePath}（已中止本次同步以防误删数据）：${error.message}`)
  }
  try {
    return {
      exists: true,
      data: JSON.parse(raw),
      mtimeIso: stat?.mtime ? stat.mtime.toISOString() : FALLBACK_EPOCH
    }
  } catch {
    throw new Error(`本地文件 ${relativePath} JSON 内容损坏（已中止本次同步，请先在自动历史中恢复）`)
  }
}

async function readDirStrictOrEmpty(dirPath) {
  try {
    return await fs.readdir(dirPath)
  } catch (error) {
    if (error.code === 'ENOENT') return []
    throw new Error(`无法读取目录 ${dirPath}（已中止本次同步以防误删数据）：${error.message}`)
  }
}

async function scanDayDatesStrict(dataDir) {
  const dates = []
  const years = (await readDirStrictOrEmpty(dataDir)).filter(name => /^\d{4}$/.test(name))
  for (const year of years) {
    const months = (await readDirStrictOrEmpty(path.join(dataDir, year))).filter(name => /^\d{2}$/.test(name))
    for (const month of months) {
      const days = (await readDirStrictOrEmpty(path.join(dataDir, year, month))).filter(name => /^\d{2}\.json$/.test(name))
      for (const dayFile of days) {
        const day = dayFile.slice(0, 2)
        if (isValidCalendarDate(year, month, day)) dates.push(`${year}-${month}-${day}`)
      }
    }
  }
  return dates
}

export function normalizeNoteMetaForIndex(note) {
  return {
    id: note.id,
    title: typeof note.title === 'string' && note.title.trim() ? note.title.trim() : '无标题便签',
    createdAt: typeof note.createdAt === 'string' && note.createdAt ? note.createdAt : FALLBACK_EPOCH,
    updatedAt: typeof note.updatedAt === 'string' && note.updatedAt ? note.updatedAt : FALLBACK_EPOCH,
    pinned: Boolean(note.pinned),
    archived: Boolean(note.archived),
    fontSize: Number.isFinite(Number(note.fontSize)) ? Math.min(24, Math.max(12, Math.round(Number(note.fontSize)))) : 14,
    dateLink: note.dateLink && typeof note.dateLink === 'object' && !Array.isArray(note.dateLink) ? note.dateLink : null
  }
}

export function normalizeEntityPayload(entityType, payload, { noteId, fallbackTs = FALLBACK_EPOCH } = {}) {
  if (entityType === 'sections') {
    if (!Array.isArray(payload)) return null
    return payload
  }
  if (entityType === 'metadata') {
    if (!payload || typeof payload !== 'object' || Array.isArray(payload)) return null
    return {
      countdowns: Array.isArray(payload.countdowns) ? payload.countdowns : [],
      analytics: Array.isArray(payload.analytics) ? payload.analytics : [],
      favorites: Array.isArray(payload.favorites) ? payload.favorites : []
    }
  }
  if (entityType === 'day_entry') {
    if (!payload || typeof payload !== 'object' || Array.isArray(payload)) return null
    if (isEmptyEntryValue(payload.value)) return null
    return {
      value: String(payload.value),
      updatedAt: typeof payload.updatedAt === 'string' && payload.updatedAt ? payload.updatedAt : fallbackTs
    }
  }
  if (entityType === 'note') {
    if (!payload || typeof payload !== 'object' || Array.isArray(payload)) return null
    const id = noteId || (typeof payload.id === 'string' ? payload.id : '')
    if (!id) return null
    return {
      id,
      title: typeof payload.title === 'string' ? payload.title : '',
      content: payload.content && typeof payload.content === 'object' && !Array.isArray(payload.content)
        ? payload.content
        : { type: 'doc', content: [{ type: 'paragraph' }] },
      createdAt: typeof payload.createdAt === 'string' && payload.createdAt ? payload.createdAt : fallbackTs,
      updatedAt: typeof payload.updatedAt === 'string' && payload.updatedAt ? payload.updatedAt : fallbackTs,
      pinned: Boolean(payload.pinned),
      archived: Boolean(payload.archived),
      fontSize: Number.isFinite(Number(payload.fontSize)) ? Math.min(24, Math.max(12, Math.round(Number(payload.fontSize)))) : 14,
      dateLink: payload.dateLink && typeof payload.dateLink === 'object' && !Array.isArray(payload.dateLink) ? payload.dateLink : null
    }
  }
  return null
}

/**
 * Scans Tessera's data directory into a flat map of canonical sync entities.
 * Throws if any existing data directory/file is unreadable or malformed so sync aborts safely.
 */
export async function scanLocalEntities(dataDir) {
  const entities = new Map()

  const sectionsFile = await readJsonStrict(dataDir, 'sections.json')
  if (sectionsFile.exists) {
    if (!Array.isArray(sectionsFile.data)) {
      throw new Error('本地 sections.json 格式损坏（已中止同步）')
    }
    entities.set('sections', {
      entityId: 'sections',
      entityType: 'sections',
      payload: sectionsFile.data,
      contentHash: computeEntityContentHash(sectionsFile.data, false),
      updatedAt: sectionsFile.mtimeIso
    })
  }

  const metadataFile = await readJsonStrict(dataDir, 'metadata.json')
  if (metadataFile.exists) {
    const normalized = normalizeEntityPayload('metadata', metadataFile.data)
    if (!normalized) throw new Error('本地 metadata.json 格式损坏（已中止同步）')
    entities.set('metadata', {
      entityId: 'metadata',
      entityType: 'metadata',
      payload: normalized,
      contentHash: computeEntityContentHash(normalized, false),
      updatedAt: metadataFile.mtimeIso
    })
  }

  const dates = await scanDayDatesStrict(dataDir)
  for (const dateStr of dates) {
    const [year, month, day] = dateStr.split('-')
    const dayFile = await readJsonStrict(dataDir, `${year}/${month}/${day}.json`)
    if (!dayFile.exists) continue
    if (!dayFile.data || typeof dayFile.data !== 'object' || Array.isArray(dayFile.data)) {
      throw new Error(`本地记录文件 ${year}/${month}/${day}.json 格式损坏（已中止同步）`)
    }
    for (const [sectionId, entry] of Object.entries(dayFile.data)) {
      const entityId = `day:${dateStr}:${sectionId}`
      if (!parseEntityId(entityId)) continue
      const normalized = normalizeEntityPayload('day_entry', entry, { fallbackTs: dayFile.mtimeIso })
      if (!normalized) continue
      entities.set(entityId, {
        entityId,
        entityType: 'day_entry',
        payload: normalized,
        contentHash: computeEntityContentHash(normalized, false),
        updatedAt: normalized.updatedAt
      })
    }
  }

  const noteFiles = await readDirStrictOrEmpty(path.join(dataDir, 'notes'))
  for (const name of noteFiles) {
    if (!name.endsWith('.json') || name === 'index.json') continue
    const noteId = name.slice(0, -5)
    const entityId = `note:${noteId}`
    if (!parseEntityId(entityId)) continue
    const noteFile = await readJsonStrict(dataDir, `notes/${name}`)
    if (!noteFile.exists) continue
    const normalized = normalizeEntityPayload('note', noteFile.data, { noteId, fallbackTs: noteFile.mtimeIso })
    if (!normalized) throw new Error(`本地便签文件 notes/${name} 格式损坏（已中止同步）`)
    entities.set(entityId, {
      entityId,
      entityType: 'note',
      payload: normalized,
      contentHash: computeEntityContentHash(normalized, false),
      updatedAt: normalized.updatedAt
    })
  }

  return entities
}

/**
 * Applies entity writes/deletions to Tessera's data directory strictly through the atomic
 * automaticBackup store so every pre-sync file is safely checkpointed.
 */
export async function applyEntityChanges(dataDir, backupStore, changes) {
  if (!changes || changes.length === 0) return { changedAreas: new Set() }

  const changedAreas = new Set()
  const dayBatches = new Map()
  let notesTouched = false

  for (const change of changes) {
    const parsed = parseEntityId(change.entityId)
    if (!parsed) continue

    if (parsed.entityType === 'sections') {
      if (!change.deleted) {
        const normalized = normalizeEntityPayload('sections', change.payload)
        if (normalized) {
          await backupStore.write('sections.json', JSON.stringify(normalized, null, 2))
          changedAreas.add('sections')
        }
      }
    } else if (parsed.entityType === 'metadata') {
      if (!change.deleted) {
        const normalized = normalizeEntityPayload('metadata', change.payload)
        if (normalized) {
          await backupStore.write('metadata.json', JSON.stringify(normalized, null, 2))
          changedAreas.add('metadata')
        }
      }
    } else if (parsed.entityType === 'day_entry') {
      const list = dayBatches.get(parsed.filePath) || []
      list.push({ sectionId: parsed.sectionId, deleted: Boolean(change.deleted), payload: change.payload })
      dayBatches.set(parsed.filePath, list)
    } else if (parsed.entityType === 'note') {
      if (change.deleted) {
        try {
          await backupStore.delete(parsed.filePath)
        } catch (error) {
          // If notes/index.json was damaged, rebuild it first then retry note deletion cleanly.
          if (/Notes index is invalid/i.test(error?.message || '')) {
            await rebuildNotesIndex(dataDir, backupStore)
            await backupStore.delete(parsed.filePath)
          } else {
            throw error
          }
        }
        notesTouched = true
        changedAreas.add('notes')
      } else {
        const normalized = normalizeEntityPayload('note', change.payload, { noteId: parsed.noteId })
        if (normalized) {
          await backupStore.write(parsed.filePath, JSON.stringify(normalized, null, 2))
          notesTouched = true
          changedAreas.add('notes')
        }
      }
    }
  }

  for (const [filePath, ops] of dayBatches.entries()) {
    const existing = await readJsonStrict(dataDir, filePath)
    const dayObj = Object.create(null)
    if (existing.exists) {
      if (!existing.data || typeof existing.data !== 'object' || Array.isArray(existing.data)) {
        throw new Error(`本地记录文件 ${filePath} 格式损坏，已跳过覆盖以保护数据`)
      }
      for (const [k, v] of Object.entries(existing.data)) {
        if (!PROTOTYPE_KEYS.has(k)) dayObj[k] = v
      }
    }
    for (const op of ops) {
      if (PROTOTYPE_KEYS.has(op.sectionId)) continue
      const normalized = op.deleted ? null : normalizeEntityPayload('day_entry', op.payload)
      if (!normalized) {
        delete dayObj[op.sectionId]
      } else {
        dayObj[op.sectionId] = normalized
      }
    }
    if (Object.keys(dayObj).length === 0) {
      await backupStore.delete(filePath)
    } else {
      await backupStore.write(filePath, JSON.stringify(dayObj, null, 2))
    }
    changedAreas.add('days')
  }

  if (notesTouched) {
    await rebuildNotesIndex(dataDir, backupStore)
  }

  return { changedAreas }
}

export async function rebuildNotesIndex(dataDir, backupStore) {
  const names = await readDirStrictOrEmpty(path.join(dataDir, 'notes'))
  const metas = []
  for (const name of names) {
    if (!name.endsWith('.json') || name === 'index.json') continue
    const noteId = name.slice(0, -5)
    if (!parseEntityId(`note:${noteId}`)) continue
    const noteFile = await readJsonStrict(dataDir, `notes/${name}`)
    if (!noteFile.exists || !noteFile.data || typeof noteFile.data !== 'object' || Array.isArray(noteFile.data)) continue
    metas.push(normalizeNoteMetaForIndex({ ...noteFile.data, id: noteId }))
  }
  metas.sort((a, b) => {
    if (a.pinned !== b.pinned) return a.pinned ? -1 : 1
    return String(b.updatedAt || '').localeCompare(String(a.updatedAt || ''))
  })
  await backupStore.write('notes/index.json', JSON.stringify(metas, null, 2))
}
