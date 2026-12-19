# ADR-003：Java 25 LTS 基线、虚拟线程、每连接独立 TLS

* 状态：已采纳并实现

## 决定

* 源码以 Java 25 LTS 为发布基线（`--release 25`），本机用 JDK 27 构建；服务端发行包带 Temurin JRE 25。
* 使用阻塞式 Socket/SSLSocket + 虚拟线程，不使用 Netty/Spring/响应式框架。
* 每个本地连接建立独立 TLS 连接；应用层自定义轻量帧（DATA/FIN/RST/PING/PONG），不做多路复用。
* 依赖仅：Jackson（JSON）、Bouncy Castle（自签证书生成）、FlatLaf（Windows UI）、JUnit（仅测试）。
  Windows 系统代理用 JDK FFM 调 `wininet.dll`，不引入 JNA。

## 理由

* LTS 维护周期长，22+ 的 FFM 已正式，无需 JNI/JNA；Java 27 可向下编译到 25。
* 虚拟线程让“一连接一线程”的阻塞 TLS/Socket 写法简单、可读、易断言超时/清理，并兼顾数百分连接。
* 独立 TLS 避免自定义多路复用状态机、 HOL blocking、流量控制与跨流故障；牺牲一些握手开销换首版稳定。
* 手动分帧支持显式半关闭 FIN，避免 SSLSocket 的 close_notify 与 TCP 半关闭语义冲突。
* 轻量约束：fat JAR 约 12 MB + 运行时；Windows jpackage 直接产出 exe；Linux 包带官方 JRE，不要求服务器装 Java。

## 后果

* 每条连接一个 TLS 握手；未来如有高延迟/高并发场景，可在协议 v2 增加会话复用/多路复用。
* 单服务端端点；无负载均衡、自动重连/迁移；隧道断开时现有流重置（浏览器会自行重试新连接）。
* 不包含 UDP/QUIC 或透明 IP 模式（另行 ADR/阶段）。
