import { useEffect, useState } from 'react'
import { useApp } from '../../context/AppContext'
import './SyncCard.css'

function formatSyncTime(iso) {
  if (!iso) return '尚未同步'
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return '尚未同步'
  return date.toLocaleString('zh-CN', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit'
  })
}

export default function SyncCard({ hidden }) {
  const { showToast, flushPendingSaves, confirm } = useApp()
  const [status, setStatus] = useState(null)
  const [mode, setMode] = useState('login')
  const [serverUrl, setServerUrl] = useState('')
  const [username, setUsername] = useState('')
  const [password, setPassword] = useState('')
  const [inviteCode, setInviteCode] = useState('')
  const [busy, setBusy] = useState(false)
  const [testing, setTesting] = useState(false)

  useEffect(() => {
    if (!window.api?.sync) return undefined
    let mounted = true
    window.api.sync.getStatus().then((initial) => {
      if (!mounted || !initial) return
      setStatus(initial)
      if (initial.serverUrl) setServerUrl(initial.serverUrl)
      if (initial.username) setUsername(initial.username)
    }).catch(() => {})
    const off = window.api.sync.onStatusChange((next) => {
      if (!mounted) return
      setStatus(next)
    })
    return () => {
      mounted = false
      off?.()
    }
  }, [])

  const isPlainHttpInput = serverUrl.trim().toLowerCase().startsWith('http://')

  const handleTestConnection = async () => {
    if (!serverUrl.trim()) {
      showToast('请先填写同步服务器地址', 'error')
      return
    }
    setTesting(true)
    try {
      const res = await window.api.sync.testConnection(serverUrl)
      if (res.ok) {
        setServerUrl(res.serverUrl)
        showToast('连接成功，同步服务端正常在线', 'success')
      } else {
        showToast(res.error || '连接失败', 'error', 5000)
      }
    } finally {
      setTesting(false)
    }
  }

  const handleSubmitAuth = async (event) => {
    event.preventDefault()
    if (!serverUrl.trim() || !username.trim() || !password) {
      showToast('请完整填写服务器地址、用户名和密码', 'error')
      return
    }
    if (mode === 'register' && !inviteCode.trim()) {
      showToast('请填写管理员发放的白名单邀请码', 'error')
      return
    }
    setBusy(true)
    try {
      await flushPendingSaves?.()
      const res = mode === 'register'
        ? await window.api.sync.register({ serverUrl, inviteCode, username, password })
        : await window.api.sync.login({ serverUrl, username, password })
      if (!res.ok) {
        showToast(res.error || (mode === 'register' ? '注册失败' : '登录失败'), 'error', 6000)
        return
      }
      setStatus(res.status)
      setPassword('')
      setInviteCode('')
      if (res.syncResult?.ok) {
        showToast(
          `已登录并完成首次同步（拉取 ${res.syncResult.pulledCount} 项，上传 ${res.syncResult.pushedCount} 项）`,
          'success',
          4000
        )
      } else {
        showToast('账号已登录，但首次同步未完成，可稍后点击「立即同步」重试', 'info', 5000)
      }
    } finally {
      setBusy(false)
    }
  }

  const handleSyncNow = async () => {
    setBusy(true)
    try {
      await flushPendingSaves?.()
      const res = await window.api.sync.syncNow()
      if (!res.ok) {
        showToast(res.error || '同步失败', 'error', 6000)
        return
      }
      setStatus(res.status)
      const { pulledCount = 0, pushedCount = 0, conflictNotes = [] } = res.result || {}
      if (conflictNotes.length === 0) {
        if (pulledCount === 0 && pushedCount === 0) {
          showToast('已是最新数据', 'success', 2000)
        } else {
          showToast(`同步完成：拉取 ${pulledCount} 项，上传 ${pushedCount} 项`, 'success', 3000)
        }
      }
    } finally {
      setBusy(false)
    }
  }

  const handleToggleAutoSync = async (checked) => {
    const res = await window.api.sync.setAutoSync(checked)
    if (res.ok) {
      setStatus(res.status)
      showToast(checked ? '已开启自动同步' : '已切换为手动同步', 'info', 2000)
    } else {
      showToast(res.error || '设置保存失败', 'error')
    }
  }

  const handleLogout = async () => {
    const accepted = await confirm({
      title: '退出云同步',
      message: '退出后将停止与服务器通信，本地数据会完整保留、不会被删除。确定退出吗？',
      confirmText: '退出登录',
      cancelText: '取消'
    })
    if (!accepted) return
    setBusy(true)
    try {
      const res = await window.api.sync.logout()
      if (res.ok) {
        setStatus(res.status)
        showToast('已退出云同步，程序恢复纯本地离线状态', 'info', 3000)
      }
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="settings-card" hidden={hidden} data-testid="settings-sync-card">
      <div className="settings-card-title">多端云同步（自托管白名单）</div>
      <div className="settings-card-desc">
        默认完全离线、不发起任何网络连接。登录你自己的同步服务端后，即可在 Windows 桌面端与 Android 手机端之间增量同步版块、每日记录、便签、倒数日与收藏；外观设置与本地文件链接仅保存在各自设备。
      </div>

      {status?.isSignedIn ? (
        <>
          <div className="settings-row">
            <div className="settings-row-text">
              <span className="settings-row-label">当前账号</span>
              <span className="settings-row-value">{status.username} · {status.serverUrl}</span>
            </div>
            <span className="sync-badge">
              <span className="sync-badge-dot" />
              {status.syncing ? '正在同步' : '已连接'}
            </span>
          </div>

          <div className="settings-row">
            <div className="settings-row-text">
              <span className="settings-row-label">最近同步时间</span>
              <span className="settings-row-value">{formatSyncTime(status.lastSyncedAt)}</span>
            </div>
          </div>

          <div className="settings-row">
            <div className="settings-row-text">
              <span className="settings-row-label">自动后台同步</span>
              <span className="settings-row-value">保存记录后自动上传，切回窗口或定时拉取手机端更新</span>
            </div>
            <label className="toggle-switch">
              <input
                type="checkbox"
                checked={Boolean(status.autoSync)}
                onChange={e => handleToggleAutoSync(e.target.checked)}
              />
              <span className="toggle-slider" />
            </label>
          </div>

          {status.isPlainHttp && (
            <div className="sync-notice sync-notice-warn">
              当前使用明文 HTTP 连接（适合测试期 IP 直连）。正式长期使用建议在服务端配置域名与 HTTPS 证书。
            </div>
          )}

          {status.lastError && (
            <div className="sync-notice sync-notice-error">
              上次同步提示：{status.lastError}
            </div>
          )}

          <div className="settings-actions">
            <button
              type="button"
              className="btn btn-primary"
              onClick={handleSyncNow}
              disabled={busy || status.syncing}
            >
              {busy || status.syncing ? '同步中...' : '立即同步'}
            </button>
            <button
              type="button"
              className="btn btn-ghost"
              onClick={handleLogout}
              disabled={busy || status.syncing}
            >
              退出登录
            </button>
          </div>
        </>
      ) : (
        <form className="sync-form" onSubmit={handleSubmitAuth}>
          <div className="segmented-control sync-mode-tabs" role="tablist" aria-label="登录或注册">
            <button
              type="button"
              role="tab"
              aria-selected={mode === 'login'}
              className={`segmented-btn ${mode === 'login' ? 'active' : ''}`}
              onClick={() => setMode('login')}
            >
              账号登录
            </button>
            <button
              type="button"
              role="tab"
              aria-selected={mode === 'register'}
              className={`segmented-btn ${mode === 'register' ? 'active' : ''}`}
              onClick={() => setMode('register')}
            >
              邀请码注册
            </button>
          </div>

          <label className="sync-field">
            <span className="sync-field-label">同步服务器地址</span>
            <div className="sync-url-row">
              <input
                className="input"
                type="text"
                placeholder="例如 http://你的服务器IP:8787 或 https://sync.example.com"
                value={serverUrl}
                onChange={e => setServerUrl(e.target.value)}
                disabled={busy}
              />
              <button
                type="button"
                className="btn btn-secondary btn-sm"
                onClick={handleTestConnection}
                disabled={testing || busy}
              >
                {testing ? '测试中...' : '测试连接'}
              </button>
            </div>
          </label>

          {isPlainHttpInput && (
            <div className="sync-notice sync-notice-warn">
              当前地址为明文 HTTP，仅建议在内测阶段 IP 直连使用；绑定域名开启 HTTPS 后直接替换地址即可。
            </div>
          )}

          {mode === 'register' && (
            <label className="sync-field">
              <span className="sync-field-label">白名单邀请码</span>
              <input
                className="input"
                type="text"
                placeholder="例如 TSR-XXXX-XXXX-XXXX"
                value={inviteCode}
                onChange={e => setInviteCode(e.target.value)}
                disabled={busy}
              />
            </label>
          )}

          <label className="sync-field">
            <span className="sync-field-label">用户名</span>
            <input
              className="input"
              type="text"
              placeholder="3-32 位字母、数字、下划线或短横线"
              value={username}
              onChange={e => setUsername(e.target.value)}
              autoComplete="username"
              disabled={busy}
            />
          </label>

          <label className="sync-field">
            <span className="sync-field-label">密码</span>
            <input
              className="input"
              type="password"
              placeholder="至少 8 位"
              value={password}
              onChange={e => setPassword(e.target.value)}
              autoComplete={mode === 'register' ? 'new-password' : 'current-password'}
              disabled={busy}
            />
          </label>

          <div className="sync-notice">
            冲突保护：若电脑与手机离线同时修改了同一天的同一个文字版块或同一条便签，同步时不会丢字——较新版本保留在原位，另一端内容会自动另存为「同步冲突副本」便签。
          </div>

          <div className="settings-actions">
            <button type="submit" className="btn btn-primary" disabled={busy}>
              {busy ? '处理中...' : (mode === 'register' ? '使用邀请码注册并同步' : '登录并同步')}
            </button>
          </div>
        </form>
      )}
    </div>
  )
}
