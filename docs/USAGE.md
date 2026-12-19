# ShadowRelay 使用教程

> 面向想从零部署 ShadowRelay 的使用者。涵盖 Linux 服务端初始化、Windows 客户端连接、规则热同步、主题、并发调优、排障与升级。
> 请仅转发你有权访问的流量；不要公开分享 `client-bootstrap.json` / `client-token.txt` / `server.key`。

## 1. 部署结构

| 角色 | 系统 | 说明 |
|---|---|---|
| 服务端 | Linux x86_64 | 终端控制台；可配 systemd；需要客户端能访问其监听端口 |
| 图形客户端 | Windows 10/11 x64 | Swing 界面；浏览器 PAC 分流；无需管理员权限 |
| 客户端（可选） | Linux | 终端菜单；需要手动配置浏览器 PAC/环境变量（不会自动修改桌面代理） |

> 服务器不一定是香港，任何你能稳定访问的 Linux 服务器均可；但目标网站是否接受该出口 IP 由网站自身策略决定。

## 2. 获取可运行文件

### 2.1 预编译包

如果仓库的 Releases 提供了包：

- Windows：`ShadowRelay-Windows-x64.zip`（解压后运行 `ShadowRelay\ShadowRelay.exe`，自带精简 JRE）；
- Linux：`ShadowRelay-Linux-x64.tar.gz`（自带 Temurin JRE 25，服务器无需预装 Java）。

> `dist/` 不提交到 Git；仅源码按本文“从源码构建”。

### 2.2 从源码构建

需要 JDK 25+（以 JDK 27 编译、release 25）与 Maven 3.9+：

```bash
mvn -B -ntp -DskipTests package
```

生成：

```text
shadowrelay-client/target/shadowrelay-client.jar   # shaded，含所有依赖
shadowrelay-server/target/shadowrelay-server.jar   # shaded，含所有依赖
```

直接运行：

```bash
# 服务端（Linux/macOS/Windows 均可运行）
java --enable-native-access=ALL-UNNAMED -jar shadowrelay-server/target/shadowrelay-server.jar

# Windows 图形客户端
java --enable-native-access=ALL-UNNAMED -Dfile.encoding=UTF-8 -jar shadowrelay-client/target/shadowrelay-client.jar

# Linux 终端客户端
java --enable-native-access=ALL-UNNAMED -jar shadowrelay-client/target/shadowrelay-client.jar --menu
```

> 透明 IP（WinDivert）实验代码存在但未启用，不属于本教程的日常路径。

## 3. Linux 服务端：初始化并启动

### 3.1 解压预编译包（或使用源码 JAR）

```bash
tar -xzf ShadowRelay-Linux-x64.tar.gz
cd ShadowRelay-Linux-x64
./shadowrelay-server
```

看到终端菜单后选：

```text
[1] 初始化 / 重新初始化服务端
[2] 前台启动服务端
[3] 导出客户端 bootstrap
[4] 修改白名单（域名 / IP CIDR / 端口；离线维护）
```

### 3.2 初始化

建议菜单选 `[1]`，依次填写：

| 提示 | 建议 |
|---|---|
| 服务器公网 IP 或域名 | 填客户端可访问的公网地址（不带 `http://`、不带端口）。仅测试环境可用内网/回环 |
| 监听端口 | 默认 `8443`；需在云安全组/系统防火墙放行 TCP 入站 |
| 允许访问的域名后缀 | 默认 78 个常用域名（Pixiv、YouTube、Google/Gmail、Spotify、TikTok、Yandex、Pornhub、Instagram、X、Telegram、Discord 等及 CDN）；可直接回车采用 |
| 额外允许的 IPv4/CIDR | 一般留空（为实验性透明模式预留；只接受公网段） |
| 允许的目标端口 | 默认 `443,80` |

初始化在 `data/` 生成：

```text
data/server.json            服务端配置（只含令牌 SHA-256，不含原始令牌）
data/server.crt             自签 EC P-256 证书
data/server.key             TLS 私钥（务必保密，权限 600）
data/client-token.txt       原始客户端令牌（务必保密）
data/client-bootstrap.json  Windows 客户端导入文件（含令牌，务必保密）
```

### 3.3 启动服务端

前台测试：

```bash
./shadowrelay-server    # 菜单选 [2]
# 或
./shadowrelay-server --run
```

看到 `服务端已启动：TLS 1.3 监听 0.0.0.0:8443 ...` 后保持进程运行；日志在 `data/logs/server.log`（约 2 MiB 轮转）。

systemd 示例（按实际目录修改，通常放在 `/opt/ShadowRelay-Linux-x64`）：

```ini
[Unit]
Description=ShadowRelay Server
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
WorkingDirectory=/opt/ShadowRelay-Linux-x64
ExecStart=/opt/ShadowRelay-Linux-x64/shadowrelay-server --run
Restart=on-failure
RestartSec=3
NoNewPrivileges=true
PrivateTmp=true
ProtectSystem=full

[Install]
WantedBy=multi-user.target
```

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now shadowrelay
sudo journalctl -u shadowrelay -f
```

放行端口示例（任选其一）：

```bash
sudo ufw allow 8443/tcp
# 或在云厂商控制台安全组放行 TCP 8443 入站
```

### 3.4 下载客户端导入文件

在你的 Windows 电脑上用加密通道下载：

```bash
scp 用户名@服务器IP:/opt/ShadowRelay-Linux-x64/data/client-bootstrap.json .
```

**不要**把 `client-bootstrap.json`、`client.token`、`server.key` 或其他 `data/` 内容上传到网盘/聊天/公开 Git 仓库。

## 4. Windows 客户端连接

1. 解压 Windows 包，放至固定目录；双击 `ShadowRelay\ShadowRelay.exe`（不要直接在压缩包里运行）。首次启动会显示带连笔描边动画的启动画面。
2. 左侧 **连接设置** → **导入连接配置…** → 选择 `client-bootstrap.json`。导入后节点地址、端口、证书指纹、分流域名与令牌会自动配置；令牌单独保存到 `%APPDATA%\ShadowRelay\secrets\client.token`。
3. 回到 **概览** → **启动安全通道**。客户端将：
   - 验证服务器 TLS 证书指纹和令牌；
   - 先发送一次 `RULE_SYNC` 把当前白名单同步到服务端；
   - 启动本地代理 `127.0.0.1:17890` 并设置 Windows 自动代理 PAC（带时间戳的 URL）。
4. 成功显示“已连接”。打开 Edge 访问 `https://www.pixiv.net/` 或其它规则内域名。**首次设置后请完全关闭并重新打开所有 Edge 窗口**。
5. 断开：点击“断开连接”会停止本地代理并恢复原先的 Windows 自动代理设置。关闭窗口时若仍在连接，会弹窗确认；确认后断开、恢复系统代理并退出。

### 系统代理说明

- 客户端只修改当前用户 `HKCU\Software\Microsoft\Windows\CurrentVersion\Internet Settings\AutoConfigURL`，不需要管理员权限；
- 只在你连接期间生效；若当前值已不是 ShadowRelay 写入的 URL，恢复时不会覆盖别的软件的新设置；
- 新版每次连接使用 `/proxy.pac?v=<timestamp>`，避免 Edge/Chromium 缓存旧 PAC 或失败结果；
- 异常退出可用 `ShadowRelay.exe --restore-proxy` 清理残留。

## 5. 在线修改分流规则（RULE_SYNC）

连接状态下进入 **分流规则**：

- **添加域名**：输入 `fanbox.cc` 或 `youtube.com`，点 **添加**；域名后缀会匹配所有子域（`pixiv.net` 匹配 `www.pixiv.net`、`i.pximg.net`）；
- **移除域名**：点规则右侧 **移除**；
- **修改端口**：顶部输入 `443,80` 并点 **应用端口**（至少保留一个；端口必须为 1–65535）；
- **导入/导出独立规则文件**：规则页顶部“独立规则文件”区域可 **导入规则 JSON…** / **导出当前规则…**。规则单独保存在配置目录的 `rules.json`（Windows：`%APPDATA%\ShadowRelay\rules.json`；Linux：`${XDG_CONFIG_HOME:-$HOME/.config}/shadowrelay/rules.json`），只含 `domains`、`ports`、`ipCidrs`，**不含服务器地址或令牌**；每次规则修改自动写入。可导入 Windows/Android 导出的 `shadowrelay-rules.json` 或 `rules.json`；选择 `client-bootstrap.json` 时只提取其中的规则，不修改节点与令牌。示例见 [rules.example.json](rules.example.json)。
- **导入/导出的语义**：Windows 规则文件包含 `ipCidrs` 时会同时替换透明 IP/CIDR；Android 导出格式没有 `ipCidrs` 时会保留当前 Windows 透明规则。`domains` 至少 1 个（或与 `ipCidrs` 组合非空），`ports` 至少 1 个；非法 JSON、未知字段、非法域名/端口、重叠 CIDR 会报错并保留原规则。文件大小上限 512 KiB。
- 发送顺序：客户端先建立新的 TLS 连接，把**完整白名单**作为 `RULE_SYNC`（type=8）发送；服务端校验令牌、规范化规则、修改内存白名单并写入 `data/server.json`，返回 `RULE_SYNC_RESULT`（type=9，OK 或错误）；
- 只有服务端成功，客户端才会写入本机 `rules.json`、`client.json` 并重建 PAC；失败时会显示原因且不应用本机修改；
- 已有连接不受影响；**新连接立即按新规则判断**；无需重启客户端或服务端；
- 启动连接时也会自动先同步一次，所以只需在客户端维护规则，不用登录服务器手工编辑。

> 旧版服务端不认识 `RULE_SYNC` 时无法热更新；请确保服务端也升级到包含 RULE_SYNC 的版本。

### 添加了域名但仍打不开？

1. 看 **运行日志** 是否出现 `已放行：<host>:443`（说明浏览器已走代理）；
2. 若出现 `已拒绝不在规则内的连接：<host>:<port>` → 把这个域名加入规则（页面加载的登录、验证码、CDN 等常来自不同子域）；
3. 若一条记录也没有 → 浏览器没有使用本地代理，参考第 7 节排查；
4. 页面/图片能开但视频黑屏：可能是该视频在当前服务器出口不可用（地区/版权/已删除/需登录），换一个视频验证。

常见需要补充的域名：

- 只需普通浏览：默认清单已覆盖大部分；
- Google 登录：`google.com`（已默认包含，覆盖 `accounts.google.com`），必要时 `accounts.google.com` 单独加入；
- Discord/网站验证码：按日志里的拒绝域名添加（例如 `hcaptcha.com`、`recaptcha.net` 等）；
- Telegram Desktop、Spotify Desktop 等原生客户端不走浏览器 PAC，本代理不适用。

## 6. 外观主题、看板娘与窗口

- **连接设置 → 外观主题**：四套预设 `霓虹玻璃 / 晴空霜光 / 绯月典藏 / 紫罗兰星轨`；点击即时切换并保存到 `%APPDATA%\ShadowRelay\ui-preferences.json`；只重建界面，不会断开连接或改动规则。
- 界面包含启动连笔字动画、页面切换过渡、加载进度条、侧栏自动隐藏与页面顶部的 ☰ 浮动按钮；窗口可缩到约 `440 × 500`，概览页支持纵向滚动。
- 图标与看板娘使用项目作者提供的龙娘与 Claude 大小姐原图；应用 `.ico`/PNG 为龙娘头像。

## 7. 故障排查

### 7.1 显示已连接，但本地代理没有收到任何请求

1. **彻底关闭所有 Edge 窗口**再重新打开；刷新页面；
2. 确认“连接设置”里“自动设置 Windows 系统代理（PAC 分流）”已勾选；
3. 查看注册表 `HKCU\Software\Microsoft\Windows\CurrentVersion\Internet Settings\AutoConfigURL`（`reg query`）；连接时应为 `http://127.0.0.1:17890/proxy.pac?v=...`；
4. 其他 VPN/全局代理/浏览器扩展可能覆盖系统代理；逐一停用测试；
5. `ShadowRelay.exe --restore-proxy` 清理残留后重新连接；
6. 检查 `client.log` 里的 PAC 设置/恢复日志与错误信息。

### 7.2 域名已放行但连接失败

- 查看客户端日志或服务端日志的错误原因：服务器不可达/超时/证书指纹不匹配/令牌无效/目标在服务端被拒绝（403）/DNS 失败/连接被对端重置等；
- 确认服务器能访问目标网站、云安全组放行客户端→服务器端口；
- 服务器重新初始化会轮换证书与令牌，需重新下载并导入 bootstrap。

### 7.3 最大并发是多少，如何提高

- `limits.maxConnections` 表示**服务器同一时刻允许的隧道连接数**（不是带宽/速度/域名数）。默认服务端 1024、客户端 256；
- 提高到例如 4096：编辑服务端 `data/server.json`：

```json
"limits": {
  "maxConnections": 4096,
  "frameBytes": 32768
}
```

  保存后**重启服务端进程**（该字段不通过 RULE_SYNC 热同步）；允许范围：服务端 1–20000，客户端 1–10000。
- 普通单机浏览器使用一般无需调高；日志出现“并发连接已达上限”才需要。

### 7.4 退出后无法上网 / 代理设置残留

执行：

```bat
ShadowRelay.exe --restore-proxy
```

或在 Windows 设置 → 网络和 Internet → 代理 中关闭“使用设置脚本”。正常断开/退出会自动恢复；仅在异常强制结束时可能需要手动清理。

### 7.5 日志与数据路径

| 系统 | 配置/数据 |
|---|---|
| Windows | `%APPDATA%\ShadowRelay\client.json`、`rules.json`、`secrets\client.token`、`logs\client.log`、`ui-preferences.json`、`proxy-state.properties` |
| Linux 服务端 | 包目录 `data/server.json`、`data/server.key`、`data/client-bootstrap.json`、`data/logs/server.log` |
| Linux 客户端 | `${XDG_CONFIG_HOME:-$HOME/.config}/shadowrelay/` 下（含 `client.json`、`rules.json`） |

不要公开分享上述目录里的令牌、私钥、bootstrap 或包含它们的日志/截图。

## 8. 升级与迁移

- **服务端升级**：停止旧进程 → 备份 `data/` → 替换程序/启动脚本 → 启动。保留原有 `data/`（证书、令牌、配置）即可继续使用；旧服务端需升级到支持 RULE_SYNC 的版本才能接收在线规则热更新。
- **Windows 客户端升级**：关闭旧客户端 → 用新包覆盖程序目录（不要删除 `%APPDATA%\ShadowRelay`）→ 启动后配置与令牌保留。
- 更新后建议检查“连接设置/外观主题/分流规则”，并重新连接一次以同步规则与 PAC。

## 9. 可选：自行重新打包发行包

- **Windows app-image**（需 Windows JDK 的 `jpackage` 与准备好的 Windows JRE）：创建一个只含 `shadowrelay-client.jar` 的输入目录，运行：

```powershell
jpackage --type app-image --name ShadowRelay --app-version 0.1.0 --vendor ShadowRelay `
  --input .\jpackage-input --main-jar shadowrelay-client.jar --main-class org.shadowrelay.client.Main `
  --icon .\packaging\windows\ShadowRelay.ico --runtime-image <Windows JRE 目录> `
  --java-options --enable-native-access=ALL-UNNAMED `
  --java-options -Dfile.encoding=UTF-8 `
  --java-options -Dstdout.encoding=UTF-8 `
  --java-options -Dstderr.encoding=UTF-8 --dest .\win-out
```

  然后把 `packaging/windows/README-Windows.txt` 与 `THIRD-PARTY-NOTICES.txt` 复制进 `win-out/ShadowRelay`，压缩为 zip。当前仓库不附带 WinDivert 到发行包（透明模式未启用）。
- **Linux tar.gz**：

```bash
python3 scripts/package-linux.py --jre /path/to/temurin-jre-25-x64 --out dist/ShadowRelay-Linux-x64.tar.gz
```

- 图标源文件：`packaging/windows/ShadowRelay.ico`、`packaging/windows/icons/icon-*.png`、`packaging/linux/ShadowRelay.png`；通过 `IconExport` 从龙娘头像重新生成。

## 10. 安全与合规提醒

- 仅用于你自己有权访问的流量；遵守所在地法律与目标服务条款。
- 项目没有第三方安全审计，适合个人自用；请勿开放成公共代理或商业服务。
- 看板娘素材由项目作者提供；若另行使用请确认素材授权。
- 许可证为 **PolyForm Noncommercial License 1.0.0**（见仓库 `LICENSE`）：允许非商业使用与二次修改，禁止售卖/商业获利。
