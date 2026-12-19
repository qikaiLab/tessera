# Tessera Android 客户端（Kotlin + Jetpack Compose）

Tessera 的原生 Android 精简伴侣应用，采用本地 SQLite 优先存储，通过自托管 `sync-server` 与 Windows 桌面端双向同步。

## 主要功能

- **记录（Today）**：按天切换日期、查看/编辑数字版块、新建纯文本文字版块；若某条记录含桌面端富文本排版（标题、列表、待办、表格、本地链接等），自动以只读富文本预览呈现，并提供**末尾无损追加段落**，确保桌面排版 100% 不被洗掉。
- **便签（Notes）**：搜索、使用中/归档切换、置顶、新建纯文本便签、已有便签无损追加与删除。
- **时间线（Timeline）**：倒序浏览历史记录、全文搜索、按版块与仅收藏筛选，点击直接跳转对应日期。
- **极简日历（Calendar）**：月历打点（有记录 / 倒数日）、点击日期跳转记录，以及倒数日分组列表（支持重复与周年计算）。
- **极简统计（Analytics）**：总览统计 + 数字版块近 30/90/365 天汇总与折线趋势图。
- **设置与同步（Settings）**：服务器地址配置（兼容 `http://` 内测直连与 `https://`）、白名单邀请码注册与账密登录、自动/手动同步、浅色/深色/跟随系统切换（单一松绿品牌主题）。

## 本地编译与安装

需要 JDK 17/21、Android SDK（API 35）与 Gradle 8.8+（或使用 Android Studio 打开 `android/` 目录）：

```bash
cd android
# 运行单元测试
gradle testDebugUnitTest

# 编译可直接安装的测试版 APK
gradle assembleDebug
```

编译产物位于：
`android/app/build/outputs/apk/debug/app-debug.apk`

将该 `.apk` 发送到 Android 8.0+ 手机，允许「安装未知来源应用」即可直接安装测试。

## 后续正式签名发布说明

若以后需要发正式签名 Release APK（不同版本覆盖安装时保留手机本地数据，需始终使用同一份 keystore）：

1. 生成一次签名密钥（切勿提交到 Git）：
   ```bash
   keytool -genkey -v -keystore tessera-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias tessera
   ```
2. 在 Android Studio 中选择 **Build → Generate Signed App Bundle / APK** 即可。
