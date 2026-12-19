# ADR-001：先实现浏览器代理模式，透明 IP 拦截列为后续阶段

* 状态：已采纳并实现
* 日期：2026-12-18

## 背景

原始目标包含“命中目标 IP 列表的出站数据包被拦截并重定向到服务器、客户端本地模拟接收、还原原始五元组”。
后续用户补充了现实场景：Windows 上用 Edge 访问仅对港澳台开放的 pixiv，拥有自己的香港 Linux 服务器，
优先跨平台稳定、安全、一键运行。

## 决定

0.1.0 先交付**浏览器代理模式**：本地回环 HTTP 代理 + PAC 域名分流 + TLS 1.3 隧道 + 香港服务端。
不修改系统 hosts、不安装驱动、不做 TLS 中间人。透明 IP 拦截（WinDivert/nftables+NAT）保留为阶段 3。

## 理由

1. pixiv 按域名/CDN 访问，纯目标 IP 列表会随 DNS、CDN、QUIC 变化；在 HTTP 代理层按域名转发更稳定。
2. HTTP 代理让浏览器把域名交给代理；DNS 可在香港服务器解析，不依赖本机解析结果，也不受 DoH/本地 DNS 污染影响。
3. 普通浏览器配置下 QUIC 不会绕过 HTTP 代理；无需额外拦截 UDP 443。
4. WinDivert 需要管理员权限、内核驱动和 Windows 版本适配；其代码无法在 Linux 直接复用，
   而代理模式在 Windows/Linux 共用同一 Java 核心，符合“跨系统稳定性最优先”。
5. 无需安装自签根证书；HTTPS 保留浏览器↔目标端到端认证，安全面更小。
6. 用户可以先在真实 Edge/pixiv 使用场景获得可用结果；透明 IP 模式作为独立能力继续实现，不牺牲首版稳定性。

## 后果

* 模式 A 不影响未使用系统代理的其它应用；它不是全机 VPN。
* 模式 B（硬性原始目标之一）目前未实现，文档与 UI 不宣称已支持。
* 平台层保留 `TransparentRedirector` SPI 与 IP 地址类型枚举，以便后续演进。

## 阶段 3 计划（尚未实现）

Windows：WinDivert 3.x 签名驱动（LGPLv3）通过 FFM 调用，仅拦截命中 IPv4/CIDR 的 TCP；
客户端重定向到本地中继并维护 `原始五元组 ↔ 本地中继 ↔ connId` 表；服务端 CIDR 白名单与 IP 上游连接；
回程还原源/目的地址与端口；FIN/RST/空闲/隧道断开回收。
Linux：评估 nftables redirect/TPROXY + FFM `getsockopt(SO_ORIGINAL_DST)`；核心协议与 NAT 表复用。
