export const ENTITY_TYPES = Object.freeze(['sections', 'metadata', 'day_entry', 'note'])

const USERNAME_RE = /^[a-zA-Z0-9_.-]{3,32}$/
const DEVICE_ID_RE = /^[a-zA-Z0-9_.-]{4,64}$/
const SAFE_SEGMENT_RE = /^[a-zA-Z0-9_-]{1,128}$/
const WINDOWS_RESERVED_RE = /^(con|prn|aux|nul|com[0-9]|lpt[0-9])$/i
const DAY_ENTRY_ID_RE = /^day:(\d{4})-(\d{2})-(\d{2}):([a-zA-Z0-9_-]{1,128})$/
const NOTE_ID_RE = /^note:([a-zA-Z0-9_-]{1,128})$/
const PLATFORMS = new Set(['windows', 'android', 'cli', 'other'])

export class ApiError extends Error {
  constructor(status, code, message, extraHeaders = {}) {
    super(message)
    this.status = status
    this.code = code
    this.extraHeaders = extraHeaders
  }
}

export function isValidCalendarDate(yearStr, monthStr, dayStr) {
  const year = Number(yearStr)
  const month = Number(monthStr)
  const day = Number(dayStr)
  if (!Number.isInteger(year) || !Number.isInteger(month) || !Number.isInteger(day)) return false
  if (year < 1900 || year > 2200 || month < 1 || month > 12 || day < 1 || day > 31) return false
  const date = new Date(Date.UTC(year, month - 1, day))
  return date.getUTCFullYear() === year && date.getUTCMonth() === month - 1 && date.getUTCDate() === day
}

export function validateUsername(raw) {
  if (typeof raw !== 'string') {
    throw new ApiError(400, 'INVALID_USERNAME', '用户名需为 3-32 位字母、数字、点、下划线或短横线')
  }
  const username = raw.trim()
  if (!USERNAME_RE.test(username)) {
    throw new ApiError(400, 'INVALID_USERNAME', '用户名需为 3-32 位字母、数字、点、下划线或短横线')
  }
  return username
}

export function validatePassword(raw) {
  if (typeof raw !== 'string' || raw.length < 8 || raw.length > 128) {
    throw new ApiError(400, 'INVALID_PASSWORD', '密码长度需在 8 到 128 位之间')
  }
  return raw
}

export function validateDeviceInfo(body = {}) {
  const deviceId = typeof body.deviceId === 'string' ? body.deviceId.trim() : ''
  if (!DEVICE_ID_RE.test(deviceId)) {
    throw new ApiError(400, 'INVALID_DEVICE_ID', '无效的设备标识')
  }
  const deviceName = typeof body.deviceName === 'string'
    ? body.deviceName.trim().slice(0, 80) || 'Tessera Device'
    : 'Tessera Device'
  const platformRaw = typeof body.platform === 'string' ? body.platform.trim().toLowerCase() : 'other'
  const platform = PLATFORMS.has(platformRaw) ? platformRaw : 'other'
  return { deviceId, deviceName, platform }
}

export function validateEntityIdentity(entityId, entityType) {
  if (typeof entityId !== 'string' || !ENTITY_TYPES.includes(entityType)) {
    throw new ApiError(400, 'INVALID_ENTITY', '无效的同步实体类型或标识')
  }
  if (entityType === 'sections') {
    if (entityId !== 'sections') throw new ApiError(400, 'INVALID_ENTITY', 'sections 实体 ID 必须为 sections')
    return
  }
  if (entityType === 'metadata') {
    if (entityId !== 'metadata') throw new ApiError(400, 'INVALID_ENTITY', 'metadata 实体 ID 必须为 metadata')
    return
  }
  if (entityType === 'day_entry') {
    const match = DAY_ENTRY_ID_RE.exec(entityId)
    if (!match || !isValidCalendarDate(match[1], match[2], match[3]) || WINDOWS_RESERVED_RE.test(match[4])) {
      throw new ApiError(400, 'INVALID_ENTITY', `无效的日期记录标识：${entityId}`)
    }
    return
  }
  if (entityType === 'note') {
    const match = NOTE_ID_RE.exec(entityId)
    if (!match || !SAFE_SEGMENT_RE.test(match[1]) || match[1].toLowerCase() === 'index' || WINDOWS_RESERVED_RE.test(match[1])) {
      throw new ApiError(400, 'INVALID_ENTITY', `无效的便签标识：${entityId}`)
    }
  }
}

export function parseNonNegativeSafeInt(raw, fallback, code, message) {
  if (raw === undefined || raw === null) return fallback
  if (typeof raw === 'number') {
    if (!Number.isSafeInteger(raw) || raw < 0) throw new ApiError(400, code, message)
    return raw
  }
  if (typeof raw === 'string' && /^\d+$/.test(raw.trim())) {
    const num = Number(raw.trim())
    if (Number.isSafeInteger(num) && num >= 0) return num
  }
  throw new ApiError(400, code, message)
}

export function validateMutation(raw) {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) {
    throw new ApiError(400, 'INVALID_MUTATION', '同步变更格式无效')
  }
  const { entityId, entityType } = raw
  validateEntityIdentity(entityId, entityType)

  if (raw.baseRev !== undefined && (typeof raw.baseRev !== 'number' || !Number.isSafeInteger(raw.baseRev) || raw.baseRev < 0)) {
    throw new ApiError(400, 'INVALID_BASE_REV', `无效的 baseRev：${raw.baseRev}`)
  }
  const baseRev = raw.baseRev ?? 0

  if (raw.deleted !== undefined && typeof raw.deleted !== 'boolean') {
    throw new ApiError(400, 'INVALID_DELETED', 'deleted 字段必须是布尔值')
  }
  const deleted = raw.deleted ?? false

  let payload = null
  if (!deleted) {
    if (raw.payload === undefined || raw.payload === null || typeof raw.payload !== 'object') {
      throw new ApiError(400, 'INVALID_PAYLOAD', `实体 ${entityId} 缺少有效数据内容`)
    }
    if (entityType === 'sections' && !Array.isArray(raw.payload)) {
      throw new ApiError(400, 'INVALID_PAYLOAD', 'sections 数据必须是数组')
    }
    if (entityType !== 'sections' && Array.isArray(raw.payload)) {
      throw new ApiError(400, 'INVALID_PAYLOAD', `实体 ${entityId} 数据必须是对象`)
    }
    payload = raw.payload
  }

  const ts = typeof raw.clientUpdatedAt === 'string' && !Number.isNaN(Date.parse(raw.clientUpdatedAt))
    ? new Date(raw.clientUpdatedAt).toISOString()
    : new Date().toISOString()

  return { entityId, entityType, baseRev, deleted, payload, clientUpdatedAt: ts }
}
