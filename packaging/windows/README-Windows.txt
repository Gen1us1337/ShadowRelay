ShadowRelay 0.3.0 · Windows x64（Wintun 系统 VPN + Relay Air UI）
====================================================================

一、快速开始
------------
1. 把整个 ShadowRelay 文件夹放到固定位置（不要在压缩包里直接运行）。
2. 右键 ShadowRelay.cmd → 以管理员身份运行（或直接双击，脚本会弹出 UAC）。
   Windows VPN 接管需要管理员权限：安装/启用 Wintun 虚拟网卡并接管系统路由与 DNS。
   也可以直接运行 ShadowRelay.exe（非管理员时可查看界面，但无法启用 VPN）。
3. 第一次打开会进入 Relay Air 界面。未配置服务器时，点「首次启用」：
   - 选择服务端生成的 client-bootstrap.json（含服务器、端口、证书指纹和令牌）；
   - 或手动填写服务器地址、端口、TLS 证书 SHA-256 指纹与令牌。
4. 点击「连接」。客户端会：
   - 用固定证书指纹的 TLS 1.3 + 令牌连接服务器；
   - 从服务器读取权威规则和配置；
   - 启动本地代理与 Wintun 数据面，接管所有应用的 TCP 流量。
5. 智能模式：命中服务器规则的域名走服务器，其余目标由本机直连。
   全局模式：除本机/私网目标外，所有 TCP 都经服务器（使用 OPEN_GLOBAL）。
   切换模式会重启 Wintun 数据面约 1–3 秒。
6. 断开或退出时，客户端停止 Wintun 引擎并关闭本地代理，系统路由与 DNS 恢复。

二、界面与主题
--------------
- Relay Air 使用顶部导航：连接、分流规则、节点配置、通道、活动；右上角齿轮进入偏好。
- 浅色与暗色主题可在「偏好」里一键切换并保存到本机；网络/规则/节点配置不受主题影响。
- 顶栏持续显示：服务器延迟（ms）、上行速率、下行速率；速率低于 1 MB/s 用 KB/s，
  达到或高于 1 MB/s 用 MB/s；断开时显示 —。
- 界面是 **Swing/Java2D 原生桌面窗口**，全部视觉由本机 Java 代码绘制；不启动本地 Web 服务，
  **不依赖 Edge、WebView2、Chrome 或任何浏览器**，也不需要网络访问本机端口。

三、规则与配置都在服务器
------------------------
- 规则只保存在服务器（server.json）。客户端不生成 rules.json，也没有导入/导出本地规则入口。
- 「分流规则」页：
  * 输入域名 →「添加到服务器」；每行「移除」→ 立即提交服务器；
  * 服务器保存成功后，先更新服务器端策略，再向所有已连接控制会话广播 rules.changed；
  * 各客户端收到事件后热更新本地代理规则，无需重启 Wintun 数据面；已有连接不中断，新连接生效；
  * 失败时保留旧规则，不会出现“本机显示已改但服务器没变”。
- 「节点配置」页只读展示服务器保存的配置（默认模式/端口/并发/超时/规则版本等）。
  修改这些配置请在服务器控制台操作；客户端不保存网络配置副本（仅保存连接地址、证书指纹、
  独立令牌文件以及界面主题）。
- 服务端控制台与 `--default-mode` 可设置默认模式；客户端首次连接读取默认模式，之后可在界面切换。

四、UDP / QUIC 与 IPv6 策略（当前版本边界）
-----------------------------------------
- 服务器端 ShadowRelay 隧道只承载 TCP（HTTPS/HTTP 以及任意 TCP 目标）。
- 智能模式：UDP 443（QUIC）被拒绝，强制浏览器/应用回落到 TCP，再按规则分流；其他 UDP 直连。
- 全局模式：除 DNS 外的 UDP 全部拒绝，避免任何 UDP 绕过服务器形成泄漏；QUIC 同样回落 TCP。
- IPv6：Wintun 只分配 IPv4 地址，DNS 的 AAAA 查询被拒绝，客户端会回落到 IPv4。
- 因此本版本不支持 UDP 游戏、VoIP 等 UDP 应用；HTTP/3（QUIC）站点会自动回落到 HTTP/2/1.1。
- DNS：Wintun 使用 FakeIP（198.18.0.0/15）。命中/未命中域名都以 CONNECT 域名形式交给
  本地代理；本地代理的“本机直连”使用独立公共 DNS 解析（223.5.5.5 / 119.29.29.29 /
  1.1.1.1 / 8.8.8.8，可用 -Dshadowrelay.direct.dns=... 覆盖），绕开 FakeIP。

五、数据面与实现边界（请必读）
------------------------------
- Wintun 只提供三层 IP 包收发，不带 TCP/IP 协议栈。本版本控制面完全自研（Java）：
  控制 API、服务器权威规则/配置、TLS 固定指纹、规则热更新、智能/全局分流、本地 HTTP 代理、
  延迟与速率、Relay Air UI、Wintun 引擎封装与打包。
- 用户态网络数据面采用随包分发的 sing-box 1.14.11（Wintun 驱动、FakeIP DNS、把全部 TCP
  经 HTTP 出站交给本地代理），因此严格来说是“自研控制面 + 成熟数据面”，不是从零实现的
  TCP/IP 协议栈。sing-box 是独立可执行文件（GPLv3），源码与许可证见 engine/ 目录。
- 选择数据面时已做过真实 Wintun 冒烟：FakeIP 能把 CONNECT 域名交给本地出站；
  Java 进程通过 process_name 直连，避免到服务器的连接和本机直连目标回到 TUN 形成环路。
- Wintun 网卡每次启动使用唯一名字 ShadowRelayVpn<随机后缀>，避免进程被强杀后残留同名设备
  导致启动卡住。进程异常退出后，如果“网络连接”里出现遗留的 ShadowRelayVpn* 网卡，
  可在设备管理器中卸载，或重启 Windows；正常断开/退出会自动清理。

六、数据位置
------------
连接信息：%APPDATA%\ShadowRelay\client.json（服务器地址/端口/证书指纹/超时等；不含规则，
          不含原始令牌）
客户端令牌：%APPDATA%\ShadowRelay\secrets\client.token（独立文件，不写入 client.json）
界面主题：%APPDATA%\ShadowRelay\relay-ui.json
运行日志：%APPDATA%\ShadowRelay\logs\client.log（连接元数据与规则版本；不含载荷/令牌）
引擎日志：%APPDATA%\ShadowRelay\runtime\wintun-engine.log（sing-box 日志；可能含目标域名）
旧版残留：旧版 system-proxy PAC 快照 %APPDATA%\ShadowRelay\proxy-state.properties 会在启动时恢复清理。
ShadowRelay 不再写入系统代理/PAC，也不安装 CA 根证书、不做 HTTPS 中间人解密。

七、故障排查
------------
* 提示“需要管理员权限”：关闭应用后右键 ShadowRelay.cmd → 以管理员身份运行。
* 提示“未找到 Wintun 引擎组件”：确认 ShadowRelay\app\engine 下存在 sing-box.exe、
  libcronet.dll、wintun.dll；不要只复制 exe 而不带 engine 目录。
* 提示证书指纹不匹配：服务器重新初始化过或证书不同；重新导入最新 client-bootstrap.json。
* 提示令牌无效：服务器重新初始化会轮换令牌；重新导入 bootstrap。
* 连接后无法上网：查看界面「活动」/ logs/client.log / runtime/wintun-engine.log；
  确认服务器可访问、服务器防火墙放行 TCP 监听端口；停用杀毒/安全软件对 Wintun 的拦截。
* 旧 Wintun 网卡导致启动慢/失败：重启电脑，或在设备管理器卸载残留的 ShadowRelayVpn* 网卡。
* 首次使用窗口未出现：查看 %APPDATA%\ShadowRelay\logs\client.log；确认显示器分辨率足够
  （默认窗口 1220×800，最小 1120×780，会自动适配可用桌面区域）。也可以运行 `ShadowRelay.exe --menu`
  使用旧终端代理模式（仅浏览器代理兼容路径，不是新的 Wintun VPN）。
* UDP/游戏/VoIP 不走服务器是当前设计边界；QUIC 已被拒绝以强制 TCP 回落。

八、从源码构建 / 测试（开发者）
------------------------------
Maven（JDK 25+，本机用 JDK 27 编译）：
  mvn -B -ntp -f pom.xml test
  mvn -B -ntp -f pom.xml -pl :shadowrelay-client,:shadowrelay-server -am package -DskipTests
引擎下载：
  python scripts/fetch-windows-engine.py
详细逐文件说明、调用关系与架构见仓库根目录 structure/README.md。
