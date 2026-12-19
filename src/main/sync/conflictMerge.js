import { randomUUID } from 'node:crypto'

function parseTs(value) {
  const ms = Date.parse(value || '')
  return Number.isFinite(ms) ? ms : 0
}

function toTiptapDoc(value) {
  if (value && typeof value === 'object' && !Array.isArray(value) && value.type === 'doc') return value
  if (typeof value === 'string') {
    const trimmed = value.trim()
    if (trimmed.startsWith('{') && trimmed.endsWith('}')) {
      try {
        const parsed = JSON.parse(trimmed)
        if (parsed && typeof parsed === 'object' && !Array.isArray(parsed) && parsed.type === 'doc') return parsed
      } catch { /* fall through to plain text */ }
    }
    return {
      type: 'doc',
      content: String(value).split(/\r?\n/).map(line => ({
        type: 'paragraph',
        content: line ? [{ type: 'text', text: line }] : []
      }))
    }
  }
  return { type: 'doc', content: [{ type: 'paragraph' }] }
}

/**
 * Union-merges sections by id so neither device silently drops a section that may hold records.
 */
export function mergeSections(localList, remoteList, { preferRemote = true } = {}) {
  const local = Array.isArray(localList) ? localList : []
  const remote = Array.isArray(remoteList) ? remoteList : []
  const map = new Map()
  const order = []

  const first = preferRemote ? remote : local
  const second = preferRemote ? local : remote

  for (const item of first) {
    if (!item || typeof item !== 'object' || Array.isArray(item) || !item.id) continue
    if (!map.has(item.id)) {
      map.set(item.id, { ...item })
      order.push(item.id)
    }
  }
  for (const item of second) {
    if (!item || typeof item !== 'object' || Array.isArray(item) || !item.id) continue
    if (!map.has(item.id)) {
      map.set(item.id, { ...item })
      order.push(item.id)
    }
  }

  return order.map((id, idx) => ({ ...map.get(id), order: idx }))
}

/**
 * Union-merges metadata.json (countdowns, analytics, favorites) without dropping entries.
 */
export function mergeMetadata(localMeta, remoteMeta, { preferRemote = true } = {}) {
  const local = localMeta && typeof localMeta === 'object' ? localMeta : {}
  const remote = remoteMeta && typeof remoteMeta === 'object' ? remoteMeta : {}

  const mergeById = (a, b) => {
    const primary = preferRemote ? (Array.isArray(b) ? b : []) : (Array.isArray(a) ? a : [])
    const secondary = preferRemote ? (Array.isArray(a) ? a : []) : (Array.isArray(b) ? b : [])
    const map = new Map()
    const list = []
    for (const item of [...primary, ...secondary]) {
      if (!item || typeof item !== 'object') continue
      const key = item.id !== undefined && item.id !== null ? String(item.id) : JSON.stringify(item)
      if (!map.has(key)) {
        map.set(key, item)
        list.push(item)
      }
    }
    return list
  }

  const favMap = new Map()
  const favPrimary = preferRemote ? (remote.favorites || []) : (local.favorites || [])
  const favSecondary = preferRemote ? (local.favorites || []) : (remote.favorites || [])
  for (const item of [...favPrimary, ...favSecondary]) {
    if (!item || typeof item.date !== 'string' || typeof item.sectionId !== 'string') continue
    const key = `${item.date}::${item.sectionId}`
    if (!favMap.has(key)) favMap.set(key, item)
  }

  return {
    countdowns: mergeById(local.countdowns, remote.countdowns),
    analytics: mergeById(local.analytics, remote.analytics),
    favorites: [...favMap.values()]
  }
}

/**
 * Resolves a true concurrent conflict on a day section entry.
 */
export function resolveDayEntryConflict({
  date,
  sectionId,
  section,
  localEntry,
  remotePayload,
  remoteDeleted,
  remoteUpdatedAt,
  now = () => new Date().toISOString()
}) {
  const localDeleted = !localEntry
  const remoteIsDeleted = Boolean(remoteDeleted) || !remotePayload
  const isNumber = section?.type === 'number'

  if (localDeleted && remoteIsDeleted) {
    return { winner: 'remote', deleted: true, payload: null, conflictNote: null }
  }
  if (localDeleted && !remoteIsDeleted) {
    return { winner: 'remote', deleted: false, payload: remotePayload, conflictNote: null }
  }
  if (!localDeleted && remoteIsDeleted) {
    return { winner: 'local', deleted: false, payload: localEntry, conflictNote: null }
  }

  const localMs = parseTs(localEntry.updatedAt)
  const remoteMs = parseTs(remotePayload.updatedAt || remoteUpdatedAt)
  const remoteWins = remoteMs > localMs

  if (isNumber) {
    return remoteWins
      ? { winner: 'remote', deleted: false, payload: remotePayload, conflictNote: null }
      : { winner: 'local', deleted: false, payload: localEntry, conflictNote: null }
  }

  const winnerPayload = remoteWins ? remotePayload : localEntry
  const loserPayload = remoteWins ? localEntry : remotePayload
  const sectionLabel = section?.name || sectionId
  const ts = now()
  const noteId = randomUUID()
  const conflictNote = {
    id: noteId,
    title: `同步冲突副本 · ${date} ${sectionLabel}`,
    content: toTiptapDoc(loserPayload.value),
    createdAt: ts,
    updatedAt: ts,
    pinned: false,
    archived: false,
    fontSize: 14,
    dateLink: { type: 'single', start: date, end: date }
  }

  return {
    winner: remoteWins ? 'remote' : 'local',
    deleted: false,
    payload: winnerPayload,
    conflictNote
  }
}

/**
 * Resolves a true concurrent conflict on a note.
 */
export function resolveNoteConflict({
  localNote,
  remoteNote,
  remoteDeleted,
  remoteUpdatedAt,
  now = () => new Date().toISOString()
}) {
  const localDeleted = !localNote
  const remoteIsDeleted = Boolean(remoteDeleted) || !remoteNote

  if (localDeleted && remoteIsDeleted) {
    return { winner: 'remote', deleted: true, payload: null, conflictNote: null }
  }
  if (localDeleted && !remoteIsDeleted) {
    return { winner: 'remote', deleted: false, payload: remoteNote, conflictNote: null }
  }
  if (!localDeleted && remoteIsDeleted) {
    return { winner: 'local', deleted: false, payload: localNote, conflictNote: null }
  }

  const localMs = parseTs(localNote.updatedAt)
  const remoteMs = parseTs(remoteNote.updatedAt || remoteUpdatedAt)
  const remoteWins = remoteMs > localMs
  const winnerNote = remoteWins ? remoteNote : localNote
  const loserNote = remoteWins ? localNote : remoteNote

  const ts = now()
  const baseTitle = (loserNote.title || '').trim() || '无标题便签'
  const conflictNote = {
    id: randomUUID(),
    title: `${baseTitle}（同步冲突副本）`,
    content: toTiptapDoc(loserNote.content),
    createdAt: ts,
    updatedAt: ts,
    pinned: false,
    archived: false,
    fontSize: Number.isFinite(Number(loserNote.fontSize)) ? Math.min(24, Math.max(12, Math.round(Number(loserNote.fontSize)))) : 14,
    dateLink: loserNote.dateLink && typeof loserNote.dateLink === 'object' && !Array.isArray(loserNote.dateLink) ? loserNote.dateLink : null
  }

  return {
    winner: remoteWins ? 'remote' : 'local',
    deleted: false,
    payload: winnerNote,
    conflictNote
  }
}
