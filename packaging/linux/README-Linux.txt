ShadowRelay Server 0.3.0 · Linux x86_64
=======================================

本包只包含 Linux 服务端（已弃用的 Linux 终端客户端不再随包分发）。
自带 Eclipse Temurin JRE 25（x86_64），服务器不需要预装 Java。

一、快速开始
------------
1. 解压到 /opt 或任意固定目录：
     tar -xzf ShadowRelay-Server-Linux-x64.tar.gz
     cd ShadowRelay-Server-Linux-x64
2. 初始化（仅首次；会生成服务器证书、客户端令牌、bootstrap、server.json）：
     ./shadowrelay-server --init --host <客户端可访问的公网 IP 或域名> --port 8443
   - 默认规则可通过 --domains / --ports / --ip-cidrs 给出；
   - 默认模式可通过 --default-mode smart|global 指定（默认 smart）。
   - 请放行服务器防火墙/云安全组的 TCP 8443 入站。
3. 前台启动（调试）：
     ./shadowrelay-server --run
   看到“服务端已启动”后，保持进程运行。
4. 生成/查看客户端 bootstrap：
     ./shadowrelay-server --print-bootstrap
   把 data/client-bootstrap.json 通过安全渠道交给客户端导入。
   该文件含客户端令牌，请勿公开发布；data/client-token.txt 等同敏感文件。

二、服务端权威规则与配置（0.3.0）
--------------------------------
服务端是规则的唯一真源。0.3.0 在保留协议 v1 帧（OPEN / DATA / FIN / RST /
PING / PONG / RULE_SYNC / RULE_SYNC_RESULT）兼容性的同时，新增：

  TYPE_API_REQUEST=10 / TYPE_API_RESPONSE=11 / TYPE_API_EVENT=12 / TYPE_OPEN_GLOBAL=13

同一 TLS 1.3 监听端口按首帧类型分流。连接后客户端建立持久控制会话，使用：
  hello / ping
  rules.list / rules.add / rules.remove
  config.get / channels.list
规则与配置保存在服务端 data/server.json；rules.add/remove 成功后：
  - 原子持久化 server.json；
  - 递增 rulesVersion（规则实际变化时）；
  - 立即更新服务端策略，并向所有已连接控制会话广播 rules.changed（含请求方）；
  - 失败不改变内存/磁盘规则，客户端不会出现“本机以为已改、服务器没改”。
客户端（Windows 0.3.0 Relay Air）不再读写本地 rules.json，只通过控制 API 增删规则；
网络/节点配置同样由服务端保存，客户端只读（config.get）。

智能模式：规则命中的 TCP 目标经服务器；其余目标由客户端本机直连。
全局模式：客户端公网 TCP 目标经 OPEN_GLOBAL 转发；本机/私网目标直连；UDP 默认阻断。
OPEN_GLOBAL 跳过域名/端口白名单，但仍做公网/SSRF 校验，并受 server.json 中
policy.allowGlobal（默认 true）控制。

旧客户端仍可继续使用 RULE_SYNC 同步白名单（兼容路径，服务端会校验令牌后热替换并
原子写回 server.json）；新客户端优先使用控制 API。Linux 终端客户端已弃用，本包不再提供。

三、数据与备份
--------------
  data/server.json            服务端配置（不含原始令牌，仅含令牌 SHA-256）
  data/server.crt/server.key  EC P-256 自签证书（私钥权限 600，请备份）
  data/client-token.txt       原始客户端令牌（600，必须保密）
  data/client-bootstrap.json  给客户端的导入文件（含令牌，600）
  data/logs/server.log        服务端日志（按大小轮转）
升级/迁移时保留整个 data/ 目录即可继续使用原有证书、令牌与 server.json。

四、systemd 示例
----------------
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

  systemctl daemon-reload && systemctl enable --now shadowrelay-server
  journalctl -u shadowrelay-server -f

五、常用命令
------------
  ./shadowrelay-server                      终端菜单（默认）
  ./shadowrelay-server --run                前台运行（systemd 用）
  ./shadowrelay-server --print-bootstrap    重新打印/生成客户端导入文件路径
  ./shadowrelay-server --init --host <IP或域名> [--port 8443] [--force]
  ./shadowrelay-server --default-mode smart|global
  ./shadowrelay-server --version | --help
  ./shadowrelay-server --config <路径>      使用指定 server.json

重新初始化（--init --force 或菜单）会轮换证书与令牌，旧客户端必须重新导入 bootstrap。
服务端默认监听 0.0.0.0:8443；证书 SHA-256 指纹由 bootstrap 带给客户端做固定校验。

六、验证与排障
--------------
* 查看客户端日志（Windows）：%APPDATA%\ShadowRelay\logs\client.log
* 查看服务端日志：data/logs/server.log 或 journalctl -u shadowrelay-server
* 客户端提示证书指纹不匹配：服务器重装/重新 init 过，或导入的是旧 bootstrap。
* 客户端提示令牌无效：令牌已轮换；重新 --print-bootstrap 并导入。
* 连接后无法访问：确认防火墙/安全组放行监听端口、服务器可访问外网、系统时间正常。
* Linux 服务端与 Windows 客户端使用同一份 shadowrelay-server.jar 的协议实现。

七、第三方组件
--------------
服务端 jar 使用 FlatLaf、Jackson、Bouncy Castle 等组件，许可见 THIRD-PARTY-NOTICES.txt。
JRE 为 Eclipse Temurin 25（GPLv2+CE）。本包不再包含任何 Windows 专属驱动或二进制。
更新说明、逐文件结构文档见仓库 structure/README.md 与根 README.md。
