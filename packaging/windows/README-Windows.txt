ShadowRelay 0.1.0 · Windows x64 客户端（浏览器代理 + 规则实时热同步）
====================================================================

一、快速开始
------------
1. 把整个 ShadowRelay 文件夹放到某个固定位置（不要在压缩包里直接运行），
   双击 ShadowRelay.exe。应用自带 Java 运行时，电脑无需预装 Java，也不需要管理员权限。
2. 第一次打开会进入图形界面“概览”，此时显示“待配置”。
3. 点击“连接设置”，点击“导入连接配置…”，选择香港服务器上生成的
   client-bootstrap.json（通过 scp 等加密方式拿到本机）。
   导入成功后，服务器地址、端口、证书指纹、分流域名和令牌都会自动配置。
4. 回到“概览”，点击“启动安全通道”。应用会先验证 TLS 1.3 证书指纹和令牌，
   再启动本地代理并设置 Edge 使用的 Windows 自动代理（PAC）。
5. 点击“打开 pixiv 验证 ↗”，或手动用 Edge 打开 https://www.pixiv.net/ 。
   只有规则内的域名走香港节点，其他网站直接连接；不需要手动配置浏览器代理。
6. 断开时点击“断开连接”即可恢复系统代理；关闭窗口时若仍在连接会先询问，
   确认后自动断开并恢复原系统代理设置。
7. “连接设置 → 外观主题”提供四套预设可随时切换（霓虹玻璃 / 晴空霜光 / 绯月典藏 /
   紫罗兰星轨），切换即时生效并保存，不影响当前连接。应用图标与界面看板娘使用
   龙娘与 Claude 大小姐原图（由使用者提供）。
8. 默认分流域名已包含 Pixiv、YouTube、Google 账号/Gmail、Spotify、TikTok、Yandex、Pornhub、Instagram、X（Twitter）、
   Telegram、Discord 及它们依赖的静态/CDN 域名；可在“分流规则”页自行增删，自动热同步。
9. “分流规则”页顶部的“独立规则文件”区域提供“导入规则 JSON…”与“导出当前规则…”：
   规则（域名、端口与透明 IP/CIDR）单独保存在 %APPDATA%\ShadowRelay\rules.json（不含令牌/服务器），
   每次修改自动写入；导入规则 JSON 会先校验，连接中则先 RULE_SYNC 到服务端，成功后才更新本机与 PAC；
   也可以选择 client-bootstrap.json，但只提取其中的规则，不会修改服务器地址、证书指纹或令牌。
   导出的文件名为 shadowrelay-rules.json，可备份、分享或给 Android 客户端导入。

二、数据位置
------------
连接配置：%APPDATA%\ShadowRelay\client.json（服务器、代理、超时等；规则以 rules.json 为准）
分流规则：%APPDATA%\ShadowRelay\rules.json（独立规则文件：domains / ports / ipCidrs，不含令牌；每次规则修改自动写入）
客户端令牌：%APPDATA%\ShadowRelay\secrets\client.token（独立文件，不写入 client.json）
运行日志：%APPDATA%\ShadowRelay\logs\client.log（只记录连接元数据）
代理恢复快照：%APPDATA%\ShadowRelay\proxy-state.properties
外观偏好：%APPDATA%\ShadowRelay\ui-preferences.json

如果在图形界面修改连接设置，有效内容会在约 0.7 秒后自动保存；连接期间连接设置会锁定，
断开后可继续修改。**“分流规则”页的域名、端口在已连接状态下仍可增删/修改**：客户端会先
以新的 TLS 连接发送 RULE_SYNC 数据包，服务端校验令牌后热替换白名单并写回 server.json，
成功后再更新本地 rules.json/client.json 与 PAC；无需重启客户端或服务端。服务端需为包含 RULE_SYNC 支持的新版。

导出/导入规则文件格式（schemaVersion=1、kind="shadowrelay-rules"）：
  { "schemaVersion": 1, "kind": "shadowrelay-rules", "domains": ["pixiv.net"], "ports": [443, 80], "ipCidrs": [] }
  - domains：域名后缀（子域一并匹配）；ports：1–65535；ipCidrs：透明 IP/CIDR 规则（仅 Windows 透明模式使用，可省略）。
  - 导入 Android 导出的规则文件（不含 ipCidrs）时，将保留本机现有的透明 IP/CIDR 规则。
  - 规则导入不改变服务器地址、证书指纹或客户端令牌；选择 client-bootstrap.json 时同样只提取规则。

三、系统代理与恢复
------------------
“自动设置 Windows 系统代理（PAC 分流）”默认开启。它只修改当前用户的
HKCU\Software\Microsoft\Windows\CurrentVersion\Internet Settings\AutoConfigURL，
将其指向 http://127.0.0.1:17890/proxy.pac ，然后通过 WinInet 通知系统刷新，不需要管理员权限。
应用会保存设置前的原值；退出或断开时：
  * 如果当前值仍是 ShadowRelay 写入的 PAC，就恢复为原来的值（或删除该值）；
  * 如果中途被其他程序修改，则不覆盖新的设置，只清理自己的快照。
若上次异常退出留下残留，重新打开应用会自动清理；也可在命令行运行：
  ShadowRelay.exe --restore-proxy

四、支持的浏览器 / 功能
-----------------------
* Microsoft Edge（Chromium）及使用 Windows 系统代理的 Chromium 浏览器。
* 本地代理只监听 127.0.0.1:17890（可在设置中修改本地端口）。
* 支持 HTTPS（HTTP CONNECT）和普通 HTTP 转发；按域名后缀规则分流，目标端口白名单共享。
* 当前版本不启用透明 IP 拦截（WinDivert）模式，仅提供浏览器代理；WinDivert 二进制不在本包内。
* 不安装任何根证书，不进行 TLS 中间人解密；HTTPS 始终是浏览器到目标网站的端到端加密。
* 浏览器通过 PAC 连接到本地代理，ShadowRelay 客户端再以 TLS 1.3（固定服务器证书指纹、
  随机令牌）连接你的香港服务器；服务器端解析域名并访问目标。

五、故障排查
------------
* 导入配置失败：确认文件是服务端 data/client-bootstrap.json，文件未被截断或修改。
* 导入分流规则失败：确认 JSON 对象包含 domains 与 ports 数组（端口为 1–65535 的整数）；具体原因显示在“分流规则”页。
  导入的规则文件若含未知字段、非法域名/端口/ CIDR 或与现有 CIDR 重叠，会拒绝应用并保留原规则。
* 提示证书指纹不匹配：服务器可能重新初始化过或证书不同；重新下载并导入最新 bootstrap。
* 提示令牌无效：同上；服务端重新初始化会轮换令牌。
* 点击启动失败：请查看“运行日志”页和 %APPDATA%\ShadowRelay\logs\client.log；
  确认能访问香港服务器的监听端口、服务器已启动、Windows 防火墙未阻止 Java 程序。
* 浏览器仍不生效：确认概览显示“已连接”；在“连接设置”确认已勾选自动设置系统代理；
  完全重启 Edge 后重试；检查 Windows 设置→网络和 Internet→代理 中“使用设置脚本”
  是否指向 127.0.0.1:17890/proxy.pac。若你同时使用其它全局代理/VPN，可能会互相覆盖。
* 退出后上网异常：运行 ShadowRelay.exe --restore-proxy，或在 Windows 代理设置中关闭
  “使用设置脚本”。程序不会覆盖其它软件在你之后改写的代理设置。
* 仅能访问规则内域名：其它域名会被本地代理直接以 403 拒绝，这是预期设计。
  需要放行更多域名：在已连接状态下直接到“分流规则”添加域名/修改端口，客户端会热同步到服务端；
  若服务端是旧版本（不识别 RULE_SYNC），请先更新并重启服务端一次。

六、命令行参数
--------------
  ShadowRelay.exe                      打开图形界面（默认）
  ShadowRelay.exe --config <路径>      指定配置文件
  ShadowRelay.exe --menu               以终端菜单运行客户端
  ShadowRelay.exe --restore-proxy      清理残留且仍属于 ShadowRelay 的系统代理设置
  ShadowRelay.exe --version
  ShadowRelay.exe --help

第三方组件许可见同目录下 THIRD-PARTY-NOTICES.txt。请遵守所在地法律及目标服务条款，
仅转发你有权访问的流量；第三方网站是否可用还取决于其自身的地域与风控策略。
