# Tessera Sync Server（腾讯云自托管同步服务端）

为 Tessera Windows 桌面端与 Android 手机端提供**白名单邀请制**双端增量同步服务。

- **零第三方 npm 依赖**：仅使用 Node.js >= 22 内置模块（`node:http`、`node:sqlite`、`node:crypto`），无需编译 C++ 扩展。
- **按用户严格隔离**：支持 4–5 人（及更多）小圈子使用，每人独立账号和数据空间。
- **实体级增量同步 + 乐观锁冲突检测**：同日不同版块自动无冲突合并，真正冲突由客户端保留双方副本。
- **跨平台可运行**：支持 Docker Compose，也支持在 Linux / Windows 腾讯云服务器上直接用 `node` 启动。

---

## 一、腾讯云服务器部署（二选一）

### 方式 A：Docker Compose（推荐，适合 Linux 服务器）

1. 在腾讯云控制台 → **防火墙 / 安全组** 放行 TCP 端口 `8787`（如果打算配域名 HTTPS，同时放行 `80` 和 `443`）。
2. 将整个 `sync-server/` 目录上传或 `git clone` 到服务器，进入目录执行：

```bash
cd sync-server
docker compose up -d --build
```

3. 验证健康状态：

```bash
curl http://127.0.0.1:8787/api/v1/health
```

4. 生成白名单邀请码（发给测试朋友，一次性使用）：

```bash
docker compose exec tessera-sync node src/cli.js invite create --count 5 --label "内测白名单"
```

### 方式 B：直接用 Node.js 启动（适合 Linux 或 Windows 服务器）

需要安装 **Node.js 22.13+**（无需执行 `npm install`）：

```bash
cd sync-server
PORT=8787 DATA_DIR=./data node src/index.js
```

Windows PowerShell 启动示例：

```powershell
cd sync-server
$env:PORT="8787"
$env:DATA_DIR=".\data"
node src/index.js
```

建议配合 `systemd` / `pm2` / Windows 计划任务保持后台常驻。

---

## 二、可选：绑定域名并开启自动 HTTPS

如果你有解析到腾讯云公网 IP 的域名（如 `sync.yourdomain.com`）：

1. 在腾讯云安全组放行 `80` 和 `443`（关闭外网 `8787`）。
2. 复制并编辑 `Caddyfile`：

```bash
cp Caddyfile.example Caddyfile
# 将里面的 sync.example.com 改成你的域名
```

3. 启动含 Caddy 的 HTTPS 栈（将 `8787` 绑定到本机回环，防止绕过反代）：

```bash
BIND_HOST=127.0.0.1 TRUST_PROXY=true docker compose --profile https up -d
```

Caddy 会自动申请并续期免费 Let's Encrypt HTTPS 证书；客户端里把服务器地址改成 `https://sync.yourdomain.com` 即可（无需重新打包 Android APK）。

---

## 三、白名单与账号管理命令

Docker 部署请在命令前加 `docker compose exec tessera-sync `：

```bash
# 生成 1 个或多个一次性邀请码
node src/cli.js invite create --count 4 --label "朋友内测" --days 30

# 查看所有邀请码及使用状态
node src/cli.js invite list

# 吊销未使用的邀请码（支持传 ID 或邀请码）
node src/cli.js invite revoke 2

# 查看已注册用户及数据量
node src/cli.js user list

# 停用 / 恢复某个用户（停用会立即踢下线所有设备）
node src/cli.js user disable alice
node src/cli.js user enable alice

# 帮忘记密码的朋友重置密码（会强制重新登录，数据保留）
node src/cli.js user reset-password alice NewPass12345
```

---

## 四、数据备份建议

所有服务端同步数据保存在 SQLite 数据库（Docker 命名卷 `tessera_data` 或本地 `DATA_DIR/tessera-sync.sqlite`）中。因开启了 WAL 模式，请勿在服务运行中直接裸拷贝单个 `.sqlite` 文件，建议短暂停服后备份，或通过 SQLite `VACUUM INTO` 生成一致性热备份：

```bash
docker compose exec tessera-sync node -e "import('node:sqlite').then(({DatabaseSync})=>{const d=new DatabaseSync('/data/tessera-sync.sqlite');d.exec(\"VACUUM INTO '/data/backup.sqlite'\");d.close()})"
```

同时 Windows 端本身保留完整的本地明文 JSON 文件与自动历史。
