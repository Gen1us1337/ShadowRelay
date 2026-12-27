# Linux 服务端与发行打包（server-only，JRE 25）

- 覆盖文件：
  - `scripts/package-linux.py`（Linux server-only 发行 tar.gz 打包脚本）
  - `packaging/linux/shadowrelay-server`（服务端启动脚本）
  - `packaging/linux/README-Linux.txt`（Linux 服务端用户手册，0.3.0 版）
  - `packaging/linux/THIRD-PARTY-NOTICES.txt`（Linux 包第三方声明，0.3.0）
  - `packaging/linux/shadowrelay-client`（**遗留**旧终端客户端启动脚本；不再被打包）
  - `packaging/linux/ShadowRelay.png`（旧图标；server-only 包不再复制）
- 相关服务端代码/文档：`shadowrelay-server/src/main/java/org/shadowrelay/server/{Main,ServerConsole,ServerSetup}.java`（`structure/server/Main.md`、`ServerConsole.md`、`ServerSetup.md`）；`shadowrelay-core/.../RelayServer.java`（`structure/core/RelayServer.md`）；协议/控制 API（`structure/protocol/*`、`structure/core/ApiMessages.md`、`ControlClient.md`）。

## 一、核心事实（先读）

1. **Linux 服务端与 Windows 服务端是同一份代码**：`shadowrelay-server/target/shadowrelay-server.jar`（Maven 多模块中的 `shadowrelay-server`）。它包含控制 API（`TYPE_API_REQUEST=10` / `RESPONSE=11` / `EVENT=12`）、`TYPE_OPEN_GLOBAL=13`、服务器权威规则/配置（`server.json`、`rulesVersion`/`configVersion`、`rules.add/remove` 持久化+广播）、`RULE_SYNC` 兼容、旧 `OPEN`/`PING`。Linux 不是单独实现。
2. **Linux 发行包改为 server-only**：不再带已弃用的 Linux 终端客户端（不复制 `shadowrelay-client.jar`、不复制 `packaging/linux/shadowrelay-client`、不复制 `ShadowRelay.png`）。`scripts/package-linux.py` 的 docstring 明确写 “The Linux terminal client is deprecated and is intentionally not included”。
3. **Linux 终端客户端已弃用且不迁移**：`shadowrelay-client` 模块中的旧 `ClientApp`/`ClientTerminal`（`--menu` 兼容路径）仍留在源码仓库并随客户端 jar 构建，用于 Windows `--menu`/历史测试；但它不是新的 Wintun VPN，也不进入 Linux 发行包。`packaging/linux/shadowrelay-client` 启动脚本仍在仓库中（历史遗留），但 `package-linux.py` 不会打包它——不要假设 Linux 包里有客户端。
4. **客户端兼容关系**：
   - Windows 0.3.0（原生 Relay Air + Wintun）→ 用控制 API（`rules.list/add/remove`、`config.get`、`channels.list`、`ping/hello`）+ `rules.changed` 事件 + `OPEN_GLOBAL`；
   - Android 0.2.1-android（WebView 方案 A）→ 仍用 `RULE_SYNC` 整表 + `OPEN`（旧协议，服务端兼容；注意其整表同步会覆盖服务器白名单，见 `structure/android/README.md`）；
   - 旧 `--menu`/Linux 终端兼容路径 → 仍用 `RULE_SYNC`/`OPEN`/`PING`（客户端 jar 内保留）。
5. **版本**：`packaging/linux/README-Linux.txt` 与 `packaging/linux/THIRD-PARTY-NOTICES.txt` 标注 **ShadowRelay Server 0.3.0 · Linux x86_64**；`shadowrelay-server` 的 `Main.VERSION = "0.3.0"`；Linux 打包脚本默认输出 `dist/ShadowRelay-Server-Linux-x64.tar.gz`。

### 本次文档编写时的同步状态（如实）

- **已更新**（仓库 2026-12-27 09:22 版）：`scripts/package-linux.py`（server-only、新输出名/包根名）、`packaging/linux/README-Linux.txt`（控制 API/OPEN_GLOBAL/服务器权威/旧客户端兼容/Linux 客户端弃用/systemd/数据文件等）、`packaging/linux/THIRD-PARTY-NOTICES.txt`（0.3.0、Linux 终端客户端不再包含）。
- **部分待同步（待 lead）**：根 `README.md` 头部已更新为 0.3.0 原生 Relay Air 说明，但其下半部分“目录结构/从源码构建与测试/发布包/已知限制/当前发布（v0.2.3）”仍描述旧的浏览器代理/Linux 客户端/旧包名 `ShadowRelay-Linux-x64.tar.gz`；`docs/USAGE.md` 的打包章节仍是旧 `package-linux.py` 用法。以本文件、`scripts/package-linux.py`、`packaging/linux/README-Linux.txt` 与代码为准；根 README/docs 由 lead 后续更新。
- `packaging/linux/shadowrelay-client` 与 `packaging/linux/ShadowRelay.png` 仍在仓库（历史文件），但 `package-linux.py` 不复制它们；后续是否删除由 lead 决定。

## 二、`scripts/package-linux.py`（server-only 打包脚本）

### 用法

```bash
python scripts/package-linux.py --jre <Linux x64 JRE 25 目录> [--out <输出 tar.gz>]
```

- `--jre`（必填）：解压后的 **Linux x64 Eclipse Temurin JRE 25** 目录，必须存在 `<jre>/bin/java`。本机工具目录：`<workspace>/.tools/linux-jre25`（来源 `<workspace>/.tools/eclipse-temurin-jre25-linux-x64.tar.gz`；`.tools` 不在仓库内）。
- `--out`（可选）：默认 `<repo>/dist/ShadowRelay-Server-Linux-x64.tar.gz`（`dist/` 被 `.gitignore` 忽略，不提交）。
- 另一必需输入：`<repo>/shadowrelay-server/target/shadowrelay-server.jar`（需先 `mvn package` 构建）。缺少任一必需输入 → `SystemExit("missing required input: <path>")`。
- 仅用 Python 3 标准库；不联网。

例：

```bash
python scripts/package-linux.py \
  --jre "C:/Users/Administrator/Documents/deepseek-harness/default-workspace/.tools/linux-jre25" \
  --out dist/ShadowRelay-Server-Linux-x64.tar.gz
```

### 打包布局（`<out>` 内）

```text
ShadowRelay-Server-Linux-x64/          # 顶层包根目录（package_root）
  shadowrelay-server                   # 启动脚本（755；来自 packaging/linux/shadowrelay-server）
  README-Linux.txt                     # 来自 packaging/linux/README-Linux.txt
  THIRD-PARTY-NOTICES.txt              # 来自 packaging/linux/THIRD-PARTY-NOTICES.txt
  lib/
    shadowrelay-server.jar             # 来自 shadowrelay-server/target/shadowrelay-server.jar（644）
  data/
    .keep                              # 空文件，保证 data/ 存在（运行时生成 server.json、证书、bootstrap、日志）
  runtime/                             # copytree(<jre>)；包含 bin/java、lib/、legal/ 等
```

不包含：`shadowrelay-client.jar`、`packaging/linux/shadowrelay-client`、`ShadowRelay.png`、任何 Windows 二进制/驱动/WinDivert、sing-box/Wintun。

### 实现步骤

1. 解析参数；`root = Path(__file__).resolve().parent.parent`（仓库根）；`jre = Path(args.jre).resolve()`；`server_jar = root / "shadowrelay-server/target/shadowrelay-server.jar"`；检查 `jre/bin/java` 与 `server_jar` 存在。
2. `out = Path(args.out).resolve()`；创建父目录。
3. 创建临时目录 `tempfile.TemporaryDirectory(prefix="shadowrelay-linux-")` → `stage = temp/ShadowRelay-Server-Linux-x64`：
   - `shutil.copytree(jre, stage / "runtime")`；
   - `stage/lib/shadowrelay-server.jar` ← 复制 server jar；
   - `stage/data/` + `stage/data/.keep`（空文件）；
   - 复制 `packaging/linux/README-Linux.txt`、`THIRD-PARTY-NOTICES.txt`、`shadowrelay-server` 到包根；`shadowrelay-server` `chmod 755`。
4. 写 `<out>`：`open(out, "wb")` → `gzip.GzipFile(filename="", mode="wb", fileobj=raw, compresslevel=6, mtime=0)` → `tarfile.open(fileobj=gz, mode="w")`：
   - 先写顶层目录条目 `ShadowRelay-Server-Linux-x64/`（DIRTYPE、mode 755、uid/gid 0、uname/gname root）；
   - 遍历 `sorted(stage.rglob("*"))`：目录 → DIRTYPE 755，uid/gid 0、root；文件 → 权限规则：
     - `runtime/bin/*`、`runtime/lib/jspawnhelper`、文件名含 `.so` → `0755`；
     - 其它 `runtime/*`、`*.jar` → `0644`；
     - `shadowrelay-server`（包根启动脚本）→ `0755`；
     - 其它（README、THIRD-PARTY、data/.keep）→ `0644`；
     - 所有条目的 `mtime=0`、`uid=gid=0`、`uname=gname="root"`（**可复现/字节稳定**的归档元数据）。
5. 打印 `Wrote <out> (<bytes> bytes)`。

### 注意点

- **必须先构建 server jar**：`mvn -B -ntp -f pom.xml -pl :shadowrelay-server -am package -DskipTests`（或全量 `package`）。脚本不调用 Maven。
- **Windows 上只能打包、不能运行**：包内 JRE 是 Linux 可执行文件；验证用 `tar -tzf` 检查清单、哈希与结构，或在 Linux 环境/容器中运行。
- **可复现归档**：固定 mtime/uid/gid/uname + gzip mtime=0 + 排序遍历；相同输入应产出相同归档（依赖 JRE 目录内容与 jar 字节稳定）。
- **权限规则**只针对本次包内文件；`runtime/` 下可执行文件靠 `runtime/bin/*`、`*.so`、`jspawnhelper` 识别，若 JRE 结构变化（新路径）需同步规则。
- 输出默认在 `dist/`（被忽略）；发布时上传到 GitHub Release 并与其它平台资产一起生成 `SHA256SUMS`（见 `structure/README.md`）。

## 三、`packaging/linux/shadowrelay-server`（启动脚本）

```sh
#!/bin/sh
# ShadowRelay Linux 服务端控制台。默认进入终端菜单；参数透传，例如 --run、--menu、--init。
set -eu
BASE=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
JAVA="$BASE/runtime/bin/java"
exec "$JAVA" \
  --enable-native-access=ALL-UNNAMED \
  -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 \
  -jar "$BASE/lib/shadowrelay-server.jar" \
  --config "$BASE/data/server.json" "$@"
```

- 定位自身目录 `BASE`；用随包 `runtime/bin/java` 启动 `lib/shadowrelay-server.jar`；固定 `--config "$BASE/data/server.json"`；`"$@"` 透传（`--run`/`--init`/`--default-mode`/`--print-bootstrap`/`--menu`/`--version`/`--help`/`--config` 等，由 `org.shadowrelay.server.Main` 解析）。
- `--enable-native-access=ALL-UNNAMED`：JDK 25+ 下 FFM/平台调用需要/避免警告；`file.encoding`/`stdout.encoding`/`stderr.encoding` 固定 UTF-8（中文控制台文案）。
- `set -eu`；LF 行尾（CRLF 已修复）；执行权限 755 由打包脚本保证。
- 若同时传 `--config` 给脚本参数，`"$@"` 中的 `--config` 在脚本内置 `--config` 之后出现，`Main` 顺序解析时会以最后一个值为准（一般无需额外传）。

### 旧的 `packaging/linux/shadowrelay-client`（遗留，不打包）

```sh
#!/bin/sh
# ShadowRelay Linux 终端客户端（不使用桌面图形界面）。默认进入编号菜单。
set -eu
BASE=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
JAVA="$BASE/runtime/bin/java"
CONFIG="${XDG_CONFIG_HOME:-$HOME/.config}/shadowrelay/client.json"
exec "$JAVA" --enable-native-access=ALL-UNNAMED \
  -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 \
  -jar "$BASE/lib/shadowrelay-client.jar" \
  --config "$CONFIG" "$@"
```

- 仍留在仓库中，但 `package-linux.py` 已不复制 `shadowrelay-client.jar` 与它；不要在新 Linux 包文档/测试里依赖它。Linux 终端客户端代码（`ClientApp`/`ClientTerminal`）保留在 `shadowrelay-client` 模块供 Windows `--menu` 兼容与旧测试使用，不迁移到新架构。

## 四、`packaging/linux/README-Linux.txt`（0.3.0 用户手册要点）

1. **标题/定位**：ShadowRelay Server 0.3.0 · Linux x86_64；本包只包含 Linux 服务端（已弃用的 Linux 终端客户端不再随包分发）；自带 Eclipse Temurin JRE 25（x86_64），无需预装 Java。
2. **一、快速开始**：解压到 `/opt` 或固定目录：`tar -xzf ShadowRelay-Server-Linux-x64.tar.gz`、`cd ShadowRelay-Server-Linux-x64`；初始化（仅首次）：`./shadowrelay-server --init --host <客户端可访问的公网 IP 或域名> --port 8443`（可用 `--domains/--ports/--ip-cidrs` 给默认规则、`--default-mode smart|global` 默认 smart；放行 TCP 8443 入站）；前台启动（调试）`./shadowrelay-server --run`；生成/查看 bootstrap：`./shadowrelay-server --print-bootstrap`，把 `data/client-bootstrap.json` 通过安全渠道交给客户端；该文件含客户端令牌，`data/client-token.txt` 等同敏感文件。
3. **二、服务端权威规则与配置（0.3.0）**：服务端是规则唯一真源；0.3.0 在保留协议 v1 帧（OPEN/DATA/FIN/RST/PING/PONG/RULE_SYNC/RULE_SYNC_RESULT）兼容性的同时新增 `TYPE_API_REQUEST=10 / TYPE_API_RESPONSE=11 / TYPE_API_EVENT=12 / TYPE_OPEN_GLOBAL=13`；同一 TLS 1.3 监听端口按首帧类型分流；连接后客户端建立持久控制会话，使用 `hello / ping / rules.list / rules.add / rules.remove / config.get / channels.list`；规则与配置保存在服务端 `data/server.json`；`rules.add/remove` 成功后原子持久化 `server.json`、实际变化时递增 `rulesVersion`、立即更新服务端策略并向所有已连接控制会话广播 `rules.changed`（含请求方）、失败不改变内存/磁盘规则；Windows 0.3.0 Relay Air 不再读写本地 `rules.json`，只通过控制 API 增删规则；网络/节点配置由服务端保存，客户端只读（`config.get`）；智能模式规则命中 TCP 目标经服务器其余本机直连；全局模式客户端公网 TCP 目标经 `OPEN_GLOBAL` 转发、本机/私网直连、UDP 默认阻断；`OPEN_GLOBAL` 跳过域名/端口白名单但仍做公网/SSRF 校验并受 `server.json` 的 `policy.allowGlobal`（默认 true）控制；旧客户端仍可用 `RULE_SYNC`（服务端校验令牌后热替换并原子写回 `server.json`）；Linux 终端客户端已弃用。
4. **三、数据与备份**：
   - `data/server.json`：服务端配置（不含原始令牌，仅含令牌 SHA-256）；
   - `data/server.crt` / `server.key`：EC P-256 自签证书（私钥权限 600，请备份）；
   - `data/client-token.txt`：原始客户端令牌（600，必须保密）；
   - `data/client-bootstrap.json`：给客户端的导入文件（含令牌，600）；
   - `data/logs/server.log`：服务端日志（按大小轮转）；
   - 升级/迁移保留整个 `data/` 即可继续使用原证书、令牌与 `server.json`。
5. **四、systemd 示例**（README-Linux 原文结构）：

```ini
[Unit]
Description=ShadowRelay Server
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
WorkingDirectory=/opt/ShadowRelay-Server-Linux-x64
ExecStart=/opt/ShadowRelay-Server-Linux-x64/shadowrelay-server --run
Restart=on-failure
RestartSec=3

[Install]
WantedBy=multi-user.target
```

   `systemctl daemon-reload && systemctl enable --now shadowrelay-server`；`journalctl -u shadowrelay-server -f`。注意 `WorkingDirectory` 指向包目录；`--run` 才前台阻塞（默认是交互菜单）；`--config` 已由启动脚本指向 `data/server.json`。
6. **五、常用命令**：`./shadowrelay-server`（终端菜单，默认）、`--run`（前台，systemd 用）、`--print-bootstrap`（重新打印/生成客户端导入文件路径）、`--init --host <IP或域名> [--port 8443] [--force]`、`--default-mode smart|global`、`--version | --help`、`--config <路径>`（使用指定 `server.json`；启动脚本已固定 `--config "$BASE/data/server.json"`，脚本参数里的 `--config` 会覆盖它）。重新初始化（`--init --force` 或菜单）会轮换证书与令牌，旧客户端必须重新导入 bootstrap。服务端默认监听 `0.0.0.0:8443`；证书 SHA-256 指纹由 bootstrap 带给客户端做固定校验。
7. **六、验证与排障**：Windows 客户端日志 `%APPDATA%\ShadowRelay\logs\client.log`；服务端日志 `data/logs/server.log` 或 `journalctl -u shadowrelay-server`；客户端提示证书指纹不匹配（服务器重装/重新 init 或导入旧 bootstrap）；令牌无效（令牌已轮换，重新 `--print-bootstrap` 并导入）；连接后无法访问（防火墙/安全组放行监听端口、服务器可访问外网、系统时间正常）；Linux 服务端与 Windows 客户端使用同一份 `shadowrelay-server.jar` 的协议实现。
8. **七、第三方组件**：服务端 jar 使用 FlatLaf、Jackson、Bouncy Castle 等组件，许可见 `THIRD-PARTY-NOTICES.txt`；JRE 为 Eclipse Temurin 25（GPLv2+CE）；本包不再包含任何 Windows 专属驱动或二进制；更新说明/逐文件结构文档见仓库 `structure/README.md` 与根 `README.md`。

## 五、`packaging/linux/THIRD-PARTY-NOTICES.txt`（第三方声明，0.3.0）

与 Windows 版相比的差异：标题为 “ShadowRelay Server 0.3.0 third-party notices”；列 Eclipse Temurin JRE 25（Linux runtime bundled in ShadowRelay-Server-Linux-x64）、FlatLaf 3.5.4（Swing UI look and feel）、Jackson 2.17.2、Bouncy Castle 1.78.1、JUnit（仅测试）、WinDivert 未启用/未打包、**Linux terminal client is deprecated and is not included in this server-only package**、不下载第三方角色素材、不额外授权 ShadowRelay 源码。打包脚本会原样复制到包根，必须随包保留。

## 六、打包与验证命令

```bash
# 1. 构建服务端 jar（仓库根；JDK 25+、Maven 3.9+）
mvn -B -ntp -f pom.xml -pl :shadowrelay-server -am package -DskipTests
#    或全量：mvn -B -ntp -f pom.xml test && mvn -B -ntp -f pom.xml -DskipTests package

# 2. 打包 server-only Linux tar.gz（JRE 25 目录：本机 workspace 根 .tools/linux-jre25）
python scripts/package-linux.py \
  --jre "C:/Users/Administrator/Documents/deepseek-harness/default-workspace/.tools/linux-jre25" \
  --out dist/ShadowRelay-Server-Linux-x64.tar.gz

# 3. 结构/清单校验（Windows Git Bash 或 Linux 环境）
tar -tzf dist/ShadowRelay-Server-Linux-x64.tar.gz | head -40
#    期望顶层：ShadowRelay-Server-Linux-x64/、其下 shadowrelay-server、README-Linux.txt、
#    THIRD-PARTY-NOTICES.txt、lib/shadowrelay-server.jar、data/.keep、runtime/...
#    确认不含 shadowrelay-client、ShadowRelay.png、Windows 二进制。

# 4. 校验和（与其它平台资产一起写入 SHA256SUMS.txt 再上传 Release）
sha256sum dist/ShadowRelay-Server-Linux-x64.tar.gz >> dist/SHA256SUMS.txt

# 5. 本地（Linux）冒烟（可选）：
#    tar -xzf dist/ShadowRelay-Server-Linux-x64.tar.gz -C /tmp/sr-test
#    cd /tmp/sr-test/ShadowRelay-Server-Linux-x64 && ./shadowrelay-server --version
#    ./shadowrelay-server --init --host <IP> --port 8443 --force   # 会生成/轮换证书与令牌，仅在测试目录
```

- 在 Windows 上只做打包与清单/哈希检查；Linux 运行冒烟需 Linux 环境（JRE 为 Linux 可执行文件）。
- 发布：最终资产名以打包输出/lead 决策为准（`dist/ShadowRelay-Server-Linux-x64.tar.gz`；旧的 `dist/ShadowRelay-Linux-x64.tar.gz` 是 v0.2.x 客户端+服务端旧包，已被 server-only 取代）。

## 七、已知边界与注意点

1. **server-only**：Linux 不再提供客户端；Linux 桌面自动代理/终端客户端不随包；`--menu` 旧终端路径只存在于客户端 jar（Windows 兼容）；Linux 用户通过 Windows 原生客户端/Android 客户端连接 Linux 服务端。
2. **Linux 服务端功能随 0.3.0 服务端代码**：控制 API、服务器权威规则、`OPEN_GLOBAL`、`RULE_SYNC` 兼容；离线编辑 `server.json` 不热加载到运行中服务端（需重启）；`--default-mode` 单用只改已有配置。
3. **需要 root/固定目录与权限**：`/opt/ShadowRelay-Server-Linux-x64`（systemd 示例）；`data/` 含私钥/令牌（600），请限制访问并备份；`--init` 重新生成会轮换凭据。
4. **防火墙**：默认 `0.0.0.0:8443`；云安全组/防火墙放行 TCP 入站；客户端固定证书指纹，不要公开 `client-bootstrap.json`/`client-token.txt`。
5. **JRE 25**：`--jre` 必须为 Linux x64 JRE 25 解压目录；升级 JRE 时替换 `.tools/linux-jre25` 并重打包；`runtime/` 随包分发、许可在 `runtime/legal/`；`THIRD-PARTY-NOTICES` 写明 JRE 版本/来源。
6. **根 README/docs 部分旧描述**：根 `README.md` 头部已更新为 0.3.0 原生 UI 说明，但下半部分（目录结构/构建/打包/发布/当前发布 v0.2.3）与 `docs/USAGE.md` 的打包章节截至本次文档编写仍为旧版；以本文件、脚本与 `README-Linux.txt` 为准，等待 lead 同步。
7. **旧 `packaging/linux/shadowrelay-client` 与 `ShadowRelay.png`**：仍在仓库但不再打包；不要把它们写进新发行说明的“包含文件”。
8. **Android 旧客户端**：仍用 `RULE_SYNC`；如同时使用 Windows 的服务器权威规则，Android 连接/改规则时可能覆盖服务器白名单（见 `structure/android/README.md`）。
9. **`--print-bootstrap` 与重复初始化**：会生成含原始令牌的 `data/client-bootstrap.json`；令牌轮换后旧客户端需重新导入；`--default-mode` 仅改已有配置（`configVersion +1`），需重启运行中的服务端才生效（内存配置）。
10. **打包可复现性**：固定时间戳/所有权/排序；若需要复现构建，还要固定 JRE 目录与 Maven 构建产物（jar 时间戳/依赖版本）。
