# ShadowRelay Wintun engine payload

这些文件在**发行打包时**放在 `ShadowRelay/engine/` 或 `ShadowRelay/app/engine/`，
由 `WindowsTunEngine` 通过 `sing-box.exe` 打开 Wintun 虚拟网卡，实现 Windows 系统 VPN。

> 二进制文件（`sing-box.exe`、`libcronet.dll`、`wintun.dll`）体积较大，**不直接提交到 Git**；
> 使用 `python scripts/fetch-windows-engine.py` 重新拉取。

| 文件 | 来源 | 版本 | SHA-256 |
|---|---|---|---|
| `sing-box.exe` | [SagerNet/sing-box](https://github.com/SagerNet/sing-box/releases/tag/v1.14.11) windows-amd64 | v1.14.11 | `221a7ecb4e3caa723f77976ed4e085d625f54d776d1425492aeef4a90cb814d6` |
| `libcronet.dll` | 同一发行包 | v1.14.11 | `605af9efeb8daeab3926f6c3f34e0f075edf31645e2952be2e2a5dca13a97fc2` |
| `wintun.dll` | [wintun.net](https://www.wintun.net/builds/wintun-0.14.1.zip) amd64 | 0.14.1 | `e5da8447dc2c320edc0fc52fa01885c103de8c118481f683643cacc3220dafce` |

## 为什么是 sing-box 数据面？

`Wintun` 只提供三层 IP 包收发，不带 TCP/IP 协议栈。Java 生态没有成熟可嵌入的
用户态 TCP/IP 栈，因此在保持自研控制面的前提下，将成熟数据面 `sing-box` 作为
子进程运行：

* **自研部分**：Java 控制面、TLS 隧道、服务器权威规则/配置、规则热更新、
  智能/全局分流、本机 HTTP 代理、延迟与速率、Relay Air UI、Wintun 引擎封装与打包；
* **数据面**：sing-box 负责 Wintun 网卡、FakeIP DNS、把全部 TCP 经 HTTP 出站交给
  `127.0.0.1:<本地代理端口>`，并把 Java 进程的流量按 `process_name` 直连以避免环路；
* 数据面配置由 `WindowsTunEngine.buildConfigJson` 生成，规则**不写入**数据面配置：
  本地 HTTP 代理读取服务器规则后即时分流，所以服务器规则增删不需要重启引擎；
  只有智能/全局切换（UDP 策略不同）才重启数据面。

## 许可证

* `LICENSE-sing-box.txt`：GPLv3（sing-box 程序）。
* `LICENSE-wintun.txt`：WireGuard LLC 的 Wintun Prebuilt Binaries License。
* 发行包还必须在 `THIRD-PARTY-NOTICES.txt` 中保留对应声明。

## 离线构建 / 安装

```bash
python scripts/fetch-windows-engine.py
```

脚本会校验 SHA-256 后解压到本目录。Windows 发行脚本随后把本目录复制到
`ShadowRelay/engine/`，并保留全部许可证文件。
