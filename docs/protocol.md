# ShadowRelay 协议 v1

> **0.3.0 扩展说明**：在保留本协议 v1 全部帧（OPEN/PING/RULE_SYNC 等）兼容性的基础上，
> 新增 `TYPE_API_REQUEST=10 / TYPE_API_RESPONSE=11 / TYPE_API_EVENT=12 / TYPE_OPEN_GLOBAL=13`，
> 用于服务器权威规则/配置控制连接、规则热更新广播与全局模式数据通道。完整定义见
> [`structure/protocol/Protocol.md`](../structure/protocol/Protocol.md)、
> [`structure/core/ApiMessages.md`](../structure/core/ApiMessages.md) 与
> [`structure/core/RelayServer.md`](../structure/core/RelayServer.md)。

本文描述客户端与服务器之间在 **TLS 1.3** 之上交换的应用层帧。所有整数为网络字节序（大端）。
一套协议同时用于 `OPEN` 中继、`PING` 探活与 `RULE_SYNC` 白名单热同步；每条本地连接使用一条独立 TLS 连接。

## 1. 传输与握手

* TCP 连接后直接进行 TLS 1.3 握手；仅启用 `TLSv1.3`。
* 服务端证书是自签 EC P-256；客户端固定 SHA-256 证书指纹（DER 编码）并检查有效期，不依赖系统信任库/域名。
* TLS 建立后，客户端发送的第一个帧必须是 `OPEN`、`PING` 或 `RULE_SYNC`。服务端处理一个请求后关闭该 TLS 连接。
* 明文控制消息中的令牌只出现在 TLS 密文内；日志不记录令牌/载荷。

## 2. 通用帧格式

| 偏移 | 字段 | 类型 | 说明 |
|---|---|---|---|
| 0 | version | u8 | 当前为 1；不匹配即协议错误 |
| 1 | type | u8 | 见下表 |
| 2 | payloadLength | u16 | 负载字节数 |
| 4 | payload | bytes[payloadLength] | 类型相关 |

普通控制帧负载最大 2048 字节；`RULE_SYNC` 负载最大 `MAX_RULE_PAYLOAD = 32768` 字节；
`DATA` 负载最大由配置 `limits.frameBytes` 决定（默认 32768，硬上限 65535）。
读取端超过上限立即报错并关闭。帧不带 padding。

 | type | 名称 | 方向 |
|---|---|---|
| 1 | OPEN | C → S |
| 2 | OPEN_RESULT | S → C |
| 3 | DATA | 双向（OPEN 成功后） |
| 4 | FIN | 双向（半关闭） |
| 5 | RST | 双向（异常重置） |
| 6 | PING | C → S |
| 7 | PONG | S → C |
| 8 | RULE_SYNC | C → S |
| 9 | RULE_SYNC_RESULT | S → C |

## 3. OPEN 负载（type=1）

| 字段 | 类型 | 说明 |
|---|---|---|
| connId | u64 | 客户端生成的非零随机连接 ID，日志关联 |
| targetPort | u16 | 1..65535 |
| addressType | u8 | 1=DOMAIN，2=IPv4，3=IPv6（当前不接受 IPv6） |
| addressLength | u16 | ≤255；DOMAIN 为小写 ASCII/IDN punycode 域名；IPv4 为点分十进制字符串 |
| address | bytes[addressLength] | 目标域名或 IPv4 字面量 |
| tokenLength | u16 | 1..512 |
| token | bytes[tokenLength] | 原始客户端令牌 |

服务端按 TLS 会话认证，并按地址类型校验：

* `DOMAIN`：规范化域名后检查域名后缀白名单与端口白名单；
* `IPv4`：只接受公网单播 IPv4，检查 `allowedIpCidrs` 与端口白名单；之后由上游连接器访问该字面量地址（浏览器代理模式默认不会发送 IPv4，主要供实验性透明 IP 模式使用）；
* `IPv6` 或未知类型返回 `BAD_REQUEST`；地址非法/不在白名单返回 `FORBIDDEN_TARGET`。

## 4. OPEN_RESULT 负载（type=2）

| 字段 | 类型 | 说明 |
|---|---|---|
| connId | u64 | 回显请求 connId；客户端必须核对 |
| status | u16 | `RelayStatus` 数字码 |
| messageLength | u16 | ≤512 |
| message | bytes[messageLength] | UTF-8 用户可读消息（可选） |

只有 status=0 (OK) 后进入数据阶段。非零状态由客户端关闭本地连接：
CONNECT 返回 403/502/503/504（按错误分类）；未建立任何上游连接或回程数据。

### RelayStatus

| 码 | 名称 | 含义 |
|---|---|---|
| 0 | OK | 成功 |
| 1 | BAD_REQUEST | 请求/域名格式错误 |
| 2 | AUTH_FAILED | 令牌无效 |
| 3 | FORBIDDEN_TARGET | 域名/端口不在白名单，或非公网目标 |
| 4 | DNS_FAILED | 服务端 DNS 解析失败/超时 |
| 5 | CONNECT_TIMEOUT | 上游连接超时 |
| 6 | CONNECT_REFUSED | 上游拒绝连接 |
| 7 | CONNECT_FAILED | 其它上游连接失败 |
| 8 | SERVER_BUSY | 服务端并发已满 |
| 9 | TOO_LARGE | 请求超过大小限制（预留） |
| 10 | INTERNAL_ERROR | 内部错误/未知码映射 |

## 5. 数据阶段

* `DATA`（type=3）：payload 为任意字节（0..frameBytes）。每次读取的本地/上游 TCP 数据块
  封装为一个 DATA 帧（不保留 TCP 分段边界语义，对端只按字节流写出）。
* `FIN`（type=4）：payload 长度 0。发送方在本方向字节流 EOF 后发送；接收方对相应
  Socket 调用 `shutdownOutput()`（半关闭）。反方向仍可继续传 DATA，直到它也发 FIN。
* `RST`（type=5）：payload 为 UTF-8 错误消息。收到或发送后立即关闭该连接全部方向。
* 数据阶段不允许出现 OPEN/PING 等其它类型；否则按协议错误 RST/关闭。
* TLS 或 TCP 异常/空闲超时：立即关闭两侧 Socket；不会无限保留半开连接。

### 半关闭时序示意

```text
客户端本地读 EOF ── DATA… → FIN ──→ 服务端转发完 DATA → shutdownOutput(上游)
                                                            │
本地 shutdownOutput ←── FIN ── 服务端读上游 EOF ←── 上游响应数据（DATA…）
```

## 6. PING / PONG

`PING`（type=6）payload：

| 字段 | 类型 |
|---|---|
| nonce | u64 |
| tokenLength | u16 (1..512) |
| token | bytes[tokenLength] |

`PONG`（type=7）payload：

| 字段 | 类型 |
|---|---|
| nonce | u64（原样回显） |
| status | u16（0=OK；2=AUTH_FAILED） |

`PING` 不打开上游连接，仅用于验证 TLS 指纹、认证与 RTT。客户端核对 nonce 和状态；
服务端处理 PONG 后关闭连接。

## 7. RULE_SYNC 负载（type=8）

客户端把**当前希望生效的完整白名单**发送给服务端（整表替换、幂等；非增量）。字段：

| 字段 | 类型 | 说明 |
|---|---|---|
| requestId | u64 | 客户端随机请求 ID；服务端在 RESULT 中原样回显 |
| tokenLength | u16 | 1..512 |
| token | bytes[tokenLength] | 原始客户端令牌 |
| domainCount | u16 | 0..256 |
| domains | 连续 `u16 长度 + UTF-8 字符串` | 期望的域名后缀列表（可为空，但 domains 与 ipv4Cidrs 至少一个非空） |
| cidrCount | u16 | 0..256 |
| ipv4Cidrs | 连续 `u16 长度 + UTF-8 字符串` | 期望的公网 IPv4/CIDR 列表，如 `1.1.1.1/32` |
| portCount | u16 | 0..64（至少一个端口） |
| ports | u16 × portCount | 1..65535，不允许 0；服务端去重排序 |

整表替换语义：白名单中未列出的域名/IP/端口在同步成功后失效（已有连接继续，**新连接**立即按新表判断）。
服务端流程：令牌校验 → 规范化/数量限制校验 → 在策略锁内替换内存列表 → `config.validate()` →
原子写入 `server.json`；任何失败回滚旧列表并返回错误。成功时内存与磁盘均已更新。

## 8. RULE_SYNC_RESULT 负载（type=9）

| 字段 | 类型 | 说明 |
|---|---|---|
| requestId | u64 | 回显请求 ID |
| status | u16 | `RelayStatus` 数字码：`OK(0)` 表示服务端内存与 `server.json` 均已生效 |
| messageLength | u16 | ≤512 |
| message | bytes[messageLength] | UTF-8 可读结果（摘要或错误原因） |

常见错误：`AUTH_FAILED(2)` 令牌无效、`BAD_REQUEST(1)` 规则非法/超限、`INTERNAL_ERROR(10)` 保存失败（已回滚）。
客户端必须核对 requestId，且仅在 `OK` 后才应用本地配置并更新 PAC；旧版服务端不识别 type=8/9，无法使用热同步。

## 9. 安全与错误处理约定

* 版本不匹配、未知类型、超长帧、截断负载→协议异常，服务端关闭连接；不尝试猜测恢复。
* 认证失败不向客户端区分“令牌不存在”与“令牌错误”；同一消息 `认证失败：令牌无效`。
* 令牌比较：服务端对收到的令牌计算 SHA-256 hex，与每个已配置项的 `tokenSha256` 做恒定时间比较。
* 服务端日志记录 connId、凭据 id、目标域名:端口、上游 IP:端口、状态、耗时、字节数；
  不记录令牌、URL 路径、HTTP 请求头或载荷。
* 后续扩展新字段/类型必须提升 `version` 或在同一版本中保持向后兼容的显式协商；
  当前实现严格限制在 v1。
