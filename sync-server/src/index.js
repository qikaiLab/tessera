import { loadServerConfig } from './config.js'
import { openSyncDatabase } from './db.js'
import { createSyncHttpServer } from './server.js'

const config = loadServerConfig()
const db = openSyncDatabase(config.dbPath)
const { server } = createSyncHttpServer({ db, config })

server.listen(config.port, config.host, () => {
  console.log(`[tessera-sync] listening on http://${config.host}:${config.port}`)
  console.log(`[tessera-sync] sqlite database: ${config.dbPath}`)
})

let shuttingDown = false

function shutdown(signal) {
  if (shuttingDown) return
  shuttingDown = true
  console.log(`[tessera-sync] received ${signal}, shutting down...`)

  const forceTimer = setTimeout(() => {
    server.closeAllConnections?.()
    try { db.close() } catch { /* ignore */ }
    process.exit(0)
  }, 5000)
  forceTimer.unref()

  server.closeIdleConnections?.()
  server.close(() => {
    clearTimeout(forceTimer)
    try { db.close() } catch { /* ignore */ }
    process.exit(0)
  })
}

process.on('SIGINT', () => shutdown('SIGINT'))
process.on('SIGTERM', () => shutdown('SIGTERM'))
