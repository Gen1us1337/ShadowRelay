ShadowRelay 0.1.0 · Linux x86_64 发行包（浏览器代理 + 规则实时热同步）
====================================================================

本包自带 Eclipse Temurin JRE 25（x86_64），服务器或 Linux 客户端都不需要预装 Java。
运行环境：Linux x86_64（x64），glibc；无桌面依赖。透明 IP 拦截（WinDivert/nftables）
属于后续阶段，本包未包含。

一、香港 Linux 服务器：初始化并启动
------------------------------------
1. 解压并进入目录：
     tar -xzf ShadowRelay-Linux-x64.tar.gz
     cd ShadowRelay-Linux-x64

2. 启动终端菜单：
     ./shadowrelay-server

3. 第一次使用选择 [1] 初始化：
   - 香港服务器公网 IP 或域名：填写客户端可访问的公网地址（不要带 http:// 或端口），
     例如 203.0.113.10。如果填的是内网/环回地址，只能在对应测试环境使用。
   - 服务端监听端口：默认 8443。请确认云安全组/系统防火墙放行 TCP 8443 入站。
   - 允许访问的域名后缀：默认包含 Pixiv、YouTube、Google 账号/Gmail、Spotify、TikTok、Yandex、Pornhub、Instagram、
     X（Twitter）、Telegram、Discord 及常用静态/CDN 域名（逗号分隔；可直接回车采用默认）。
     每条规则既匹配根域名，也匹配所有子域名。例如 pixiv.net 匹配 pixiv.net 和 *.pixiv.net。
   - 允许访问的目标端口：默认 443,80。

   初始化会生成：
     data/server.json           服务端配置（不含原始令牌，只含令牌 SHA-256）
     data/server.crt/server.key EC P-256 自签证书（私钥 600 权限）
     data/client-token.txt      原始客户端令牌（600 权限，必须保密）
     data/client-bootstrap.json 给 Windows 客户端的导入文件（含令牌，600 权限）

4. 菜单选择 [2] 在前台启动服务端。看到“服务端已启动”后，保持该窗口/进程运行。
   服务端启动后，Windows 客户端在连接中增删域名或修改端口会发送 RULE_SYNC 数据包；
   服务端校验令牌后热替换内存白名单并原子写回 data/server.json，**无需重启服务端**。
   现有连接继续保持，新连接立即按新规则匹配。
   如使用 systemd，可用 systemd 示例（把目录换成实际路径）：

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

   保存为 /etc/systemd/system/shadowrelay.service 后：
     sudo systemctl daemon-reload
     sudo systemctl enable --now shadowrelay
     sudo journalctl -u shadowrelay -f

   放行端口示例（按实际防火墙选择）：
     sudo ufw allow 8443/tcp
     或云厂商控制台安全组放行 TCP 8443 入站。

5. 从本地电脑下载客户端导入文件（使用加密通道）：
     scp 用户名@服务器IP:/opt/ShadowRelay-Linux-x64/data/client-bootstrap.json .
   把 client-bootstrap.json 放到 Windows 电脑。此文件包含原始令牌，不要发公开聊天、
   不要上传网盘公开链接、不要提交到 Git。

二、Windows 客户端
-------------------
1. 解压 ShadowRelay-Windows-x64.zip，双击 ShadowRelay\ShadowRelay.exe。
2. 进入“连接设置”→ 点击“导入连接配置…”→ 选择 client-bootstrap.json。
   生产默认证书指纹、令牌、服务器地址和分流域名会自动填入，令牌写入
   %APPDATA%\ShadowRelay\secrets\client.token，不会写入 client.json。
3. 回到“概览”，点击“启动安全通道”。应用先验证 TLS 1.3 证书指纹和客户端令牌，
   通过后启动仅监听 127.0.0.1 的本地 HTTP 代理，并把 Edge 的系统自动代理（PAC）
   指向本机回环地址。无需手动设置浏览器代理。
4. 点击“打开 pixiv 验证 ↗”，或在 Edge 打开 https://www.pixiv.net/ 。
   只有分流规则中的域名走香港节点，其他网站保持直连。HTTPS 加密始终是浏览器到
   pixiv 的端到端加密，ShadowRelay 不解密网页内容或安装任何根证书。
5. “连接设置 → 外观主题”可随时切换四套主题（霓虹玻璃 / 晴空霜光 / 绯月典藏 / 紫罗兰星轨），
   实时生效并保存到 ui-preferences.json，不中断连接。应用图标与看板娘使用龙娘、Claude 大小姐原图。
6. 已连接时也可在“分流规则”页增删域名、调整端口，客户端会自动 RULE_SYNC 到香港服务端并热生效。
   “分流规则”页还提供“导入规则 JSON…”与“导出当前规则…”：规则独立保存在 %APPDATA%\ShadowRelay\rules.json
   （域名、端口与透明 IP/CIDR，不含令牌）；支持导入 ShadowRelay 规则文件、Android 导出的规则文件或
   client-bootstrap.json（只提取规则，不改服务器与令牌）。
7. 退出时请使用窗口关闭按钮并确认；程序会断开连接并恢复原来的 Windows 自动代理设置。
   若异常退出，重新打开应用会清理仍属于 ShadowRelay 的残留 PAC 设置；
   也可以运行：ShadowRelay.exe --restore-proxy

三、Linux 客户端（终端菜单）
----------------------------
在另一台 Linux x86_64 机器/桌面环境：
     ./shadowrelay-client
根据编号菜单导入 client-bootstrap.json（[3]），测试节点（[2]），启动代理（[1]）。
Linux 终端版不会自动修改桌面系统代理；启动后会显示 PAC 地址和本地 HTTP 代理地址
（默认 127.0.0.1:17890），请在支持 PAC 的浏览器或环境变量中配置。
本包主要用于 Linux 服务器；Linux 图形化客户端不是本期目标。

四、常用命令与文件位置
----------------------
  ./shadowrelay-server                 服务端终端菜单
  ./shadowrelay-server --run           前台运行（systemd 用）
  ./shadowrelay-server --print-bootstrap   重新生成客户端导入文件并打印路径
  ./shadowrelay-server --init --host <公网IP或域名> [--port 8443]
      [--domains pixiv.net,pximg.net,pixiv.org] [--ports 443,80] [--force]
  ./shadowrelay-client                  Linux 终端客户端菜单
  ./shadowrelay-client --menu           强制终端菜单
  ./shadowrelay-client --config <路径>  指定客户端配置

服务端配置：data/server.json
服务端日志：data/logs/server.log（按 2 MiB 轮转）
Windows 配置：%APPDATA%\ShadowRelay\client.json（规则独立保存为 %APPDATA%\ShadowRelay\rules.json）
Windows 令牌：  %APPDATA%\ShadowRelay\secrets\client.token
Windows 日志：  %APPDATA%\ShadowRelay\logs\client.log
Linux 配置：    ${XDG_CONFIG_HOME:-$HOME/.config}/shadowrelay/client.json（规则独立保存为同目录 rules.json）

服务端重新初始化（菜单 [1] 或 --init --force）会轮换证书和令牌，旧客户端必须重新导入。
服务端白名单与客户端分流域名已通过 RULE_SYNC 联动：客户端添加/移除域名或修改端口时会发送
完整期望白名单，服务端热替换并写回 data/server.json；无需手工编辑或重启服务端。
服务端菜单 [4] 仍可用于离线维护；**旧版服务端必须更新到包含 RULE_SYNC 的构建**才能接收该帧。
客户端启动时也会先执行一次规则热同步。

五、从源码重建
--------------
工程为 Maven 多模块，源码基线 Java 25 LTS：
  mvn -DskipTests package
Windows 一键目录：使用 JDK 自带 jpackage --type app-image 打包 shadowrelay-client.jar，
并添加 --java-options --enable-native-access=ALL-UNNAMED。
Linux 包：把 Temurin JRE 25 放到 runtime/，把两个 JAR 放到 lib/，再加本目录的
启动脚本即可；也可以参考 scripts/package-linux.py。
自动化测试：mvn test（含 RULE_SYNC 协议/服务端热同步集成测试；Windows 系统代理测试默认跳过，
设置 SHADOWRELAY_WINPROXY_TEST=true 后可执行真实注册表测试；透明 IP 实验测试默认跳过）。

六、安全与边界
--------------
* 客户端 ↔ 服务器：TLS 1.3，服务端使用自签 EC P-256 证书，客户端固定 SHA-256 指纹；
  每个连接都在 TLS 内携带客户端令牌；服务端只保存令牌的 SHA-256。
* 服务端：域名后缀 + 端口白名单、DNS 在服务器端解析、拒绝回环/私网/链路本地/文档/
  组播等非公网地址（防 SSRF 和 DNS 重绑定），并限制握手、帧长、并发和空闲超时。
* 本地代理只绑定回环地址；客户端配置与令牌分离。日志只记录连接元数据，不记录载荷。
* 浏览器对 pixiv 的 HTTPS 是端到端加密，ShadowRelay 不替目标网站出示证书，也不做 MITM。
* 目标站点是否接受香港服务器 IP 取决于目标自身的服务策略、地域限制和风控；本软件
  不能保证第三方网站一定可用。请遵守所在地法律与目标服务条款，仅转发你有权访问的流量。
* 当前发行版只启用浏览器代理模式（按域名分流、HTTP CONNECT 和普通 HTTP）。透明 IP
  拦截模式（WinDivert 等）尚在实验阶段，未启用、不在本包内。

七、故障排查
------------
* “无法监听 0.0.0.0:8443”：端口被占用或权限不足，换 --port 或释放端口。
* 启动后浏览器无效果：确认在“连接设置”已经导入 bootstrap 且“自动设置 Windows 系统代理”
  勾选；检查概览是否显示“已连接”；查看“运行日志”页。
* 连接失败显示“证书指纹不匹配”：确认导入的是当前服务器的 client-bootstrap.json；
  若服务端重新初始化过，旧 bootstrap 已失效，需要重新下载并导入。
* 超时或连接被拒绝：确认云安全组/系统防火墙放行服务端监听端口、服务器可访问公网。
* 客户端提示令牌无效：检查是否导入最新 bootstrap；服务端重新初始化会轮换令牌。
* 无法恢复系统代理：运行 ShadowRelay.exe --restore-proxy；或在 Windows 设置中关闭
  “使用设置脚本”并确保 HKCU\...\Internet Settings\AutoConfigURL 未被其它软件占用。
