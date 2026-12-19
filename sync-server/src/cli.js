#!/usr/bin/env node
import { loadServerConfig } from './config.js'
import { openSyncDatabase } from './db.js'
import { createSyncService } from './syncService.js'

const KNOWN_COMMANDS = new Set([
  'invite:create',
  'invite:list',
  'invite:revoke',
  'user:list',
  'user:disable',
  'user:enable',
  'user:reset-password'
])

function parseFlags(args, valueFlags = new Set()) {
  const flags = {}
  const positionals = []
  for (let i = 0; i < args.length; i += 1) {
    const token = args[i]
    if (token === '--') {
      positionals.push(...args.slice(i + 1))
      break
    }
    if (token.startsWith('--')) {
      const eq = token.indexOf('=')
      if (eq > 2) {
        const key = token.slice(2, eq)
        if (valueFlags.has(key)) {
          flags[key] = token.slice(eq + 1)
          continue
        }
      } else {
        const key = token.slice(2)
        if (valueFlags.has(key)) {
          const next = args[i + 1]
          if (next === undefined || next.startsWith('--')) {
            throw new Error(`参数 --${key} 需要提供一个值`)
          }
          flags[key] = next
          i += 1
          continue
        }
      }
    }
    positionals.push(token)
  }
  return { flags, positionals }
}

function printHelp() {
  console.log(`Tessera Sync 管理员命令行工具

用法：
  node src/cli.js invite create [--count 1] [--label "朋友备注"] [--days 30]
  node src/cli.js invite list
  node src/cli.js invite revoke <邀请码或ID>

  node src/cli.js user list
  node src/cli.js user disable <用户名>
  node src/cli.js user enable <用户名>
  node src/cli.js user reset-password <用户名> <新密码(至少8位)>
`)
}

const [group, action, ...rest] = process.argv.slice(2)
if (!group || !action || group === '--help' || group === '-h') {
  printHelp()
  process.exit(0)
}

const commandKey = `${group}:${action}`
if (!KNOWN_COMMANDS.has(commandKey)) {
  printHelp()
  process.exit(1)
}

const config = loadServerConfig()
const db = openSyncDatabase(config.dbPath)
const service = createSyncService(db, { sessionTtlDays: config.sessionTtlDays })

try {
  if (commandKey === 'invite:create') {
    const { flags } = parseFlags(rest, new Set(['count', 'label', 'days']))
    const count = Math.min(50, Math.max(1, Number.parseInt(String(flags.count ?? '1'), 10) || 1))
    const label = typeof flags.label === 'string' ? flags.label : ''
    const expiresInDays = flags.days !== undefined ? Number(flags.days) : null
    console.log(`正在生成 ${count} 个白名单一次性邀请码（请妥善发给测试用户，仅此处完整显示一次）：\n`)
    for (let i = 0; i < count; i += 1) {
      const invite = service.createInvite({ label, expiresInDays })
      const exp = invite.expiresAt ? `  有效期至 ${invite.expiresAt}` : '  长期有效'
      const tag = invite.label ? `  备注: ${invite.label}` : ''
      console.log(`  #${invite.id}  ${invite.code}${tag}${exp}`)
    }
  } else if (commandKey === 'invite:list') {
    const invites = service.listInvites()
    if (invites.length === 0) {
      console.log('暂无邀请码。')
    } else {
      for (const item of invites) {
        const status = item.usedBy
          ? `已使用 (${item.usedBy})`
          : item.revoked
            ? '已吊销'
            : (item.expiresAt && item.expiresAt < new Date().toISOString() ? '已过期' : '可用')
        console.log(`#${item.id}\t${item.codeHint}\t${status}\t${item.label || '-'}\t${item.createdAt}`)
      }
    }
  } else if (commandKey === 'invite:revoke') {
    const { positionals } = parseFlags(rest)
    const target = positionals[0]
    if (!target) throw new Error('请指定要吊销的邀请码或 ID')
    const ok = service.revokeInvite(target)
    console.log(ok ? `已吊销邀请码 ${target}` : `未找到可用的邀请码：${target}`)
  } else if (commandKey === 'user:list') {
    const users = service.listUsers()
    if (users.length === 0) {
      console.log('暂无已注册用户。')
    } else {
      for (const u of users) {
        const status = u.disabled ? '已停用' : '正常'
        console.log(`#${u.id}\t${u.username}\t${status}\trev=${u.latestRev}\t实体数=${u.entityCount}\t活跃会话=${u.activeSessions}`)
      }
    }
  } else if (commandKey === 'user:disable') {
    const { positionals } = parseFlags(rest)
    const username = positionals[0]
    if (!username) throw new Error('请指定用户名')
    const ok = service.setUserDisabled(username, true)
    console.log(ok ? `已停用用户 ${username} 并吊销其所有设备登录态。` : `未找到用户：${username}`)
  } else if (commandKey === 'user:enable') {
    const { positionals } = parseFlags(rest)
    const username = positionals[0]
    if (!username) throw new Error('请指定用户名')
    const ok = service.setUserDisabled(username, false)
    console.log(ok ? `已恢复用户 ${username}。` : `未找到用户：${username}`)
  } else if (commandKey === 'user:reset-password') {
    const [username, newPassword] = rest
    if (!username || !newPassword) throw new Error('用法：node src/cli.js user reset-password <用户名> <新密码>')
    const ok = service.resetUserPassword(username, newPassword)
    console.log(ok ? `已重置用户 ${username} 的密码，原登录态已全部失效。` : `未找到用户：${username}`)
  }
} catch (error) {
  console.error(`操作失败：${error.message}`)
  process.exitCode = 1
} finally {
  try { db.close() } catch { /* ignore */ }
}
