# ShadowVpnService.java（Android 10+ 前台 VPN 服务：方案 A 系统 HTTP 代理宣告）

- 路径：`android/app/src/main/java/org/shadowrelay/android/ShadowVpnService.java`
- 所属包：`org.shadowrelay.android`；`public class ShadowVpnService extends VpnService`
- 清单声明：`exported=true`、`foregroundServiceType="specialUse"`、`permission="android.permission.BIND_VPN_SERVICE"`、`intent-filter action android.net.VpnService`、`property PROPERTY_SPECIAL_USE_FGS_SUBTYPE="VPN HTTP proxy for user-configured domain rules"`。
- 角色：收到 `ACTION_START` 后以前台服务启动：校验配置 → `PING` 探活 → `RULE_SYNC` 同步白名单 → 启动 `LocalProxy` → `VpnService.Builder.establish()`（`setHttpProxy(127.0.0.1:17890)`）→ 标记 VPN 运行；`ACTION_STOP` 或系统撤销时清理停止。

## 一、常量与字段

| 名称 | 值/类型 | 说明 |
| --- | --- | --- |
| `ACTION_START` | `"org.shadowrelay.android.action.START"` | 启动动作（`MainActivity.launchVpn`） |
| `ACTION_STOP` | `"org.shadowrelay.android.action.STOP"` | 停止动作（`MainActivity.toggleVpn` 运行中/启动中时） |
| `CHANNEL_ID` | `"shadowrelay_vpn"` | 前台通知渠道（IMPORTANCE_LOW、无角标） |
| `NOTIFICATION_ID` | `7` | 通知 id |
| `tun` | `ParcelFileDescriptor` | VPN 接口 fd（仅用于保持 VPN 与排空） |
| `startThread` | `Thread` | `sr-vpn-start`（bootstrap 线程） |
| `drainThread` | `Thread` | `sr-vpn-drain`（排空 tun fd） |
| `stopping` / `serviceStarted`（volatile） | boolean | 取消标志 / 已启动保护（防重复 `onStartCommand`） |

## 二、生命周期

### `onCreate()`

- 创建通知渠道（`NotificationManager.createNotificationChannel`，IMPORTANCE_LOW，描述“ShadowRelay VPN 本地代理运行状态”，`setShowBadge(false)`）；
- `RelayApp.get(this)` 确保进程状态中心初始化。

### `onStartCommand(Intent intent, int flags, int startId)`

1. `action == ACTION_STOP` → `shutdown("已断开连接")`、`stopSelf()`、返回 `START_NOT_STICKY`。
2. 若 `serviceStarted` 或 `startThread` 仍存活 → 直接返回 `START_NOT_STICKY`（幂等）。
3. `startForegroundCompat("正在连接 ShadowRelay…")`；`stopping=false`；`serviceStarted=true`；`app.setVpnStarting(true)`、`app.clearError()`；启动 `new Thread(this::bootstrap, "sr-vpn-start")`；返回 `START_NOT_STICKY`（不自动重启服务）。

### `bootstrap()`（`sr-vpn-start` 线程）

1. `cfg = app.config()`；`!cfg.isConfigured()` → `IOException("请先导入 client-bootstrap.json")`。
2. `log("正在验证节点 TLS 证书指纹与令牌…")`；`long latency = RelayClient.ping(cfg)`（TLS + `PING`/`PONG`）；`stopping` 则返回；`app.setLatency(latency)`；`log("节点可用：TLS 1.3 指纹与令牌验证通过，延迟约 N ms")`。
3. `String syncMessage = RelayClient.syncRules(cfg)`（整表 `RULE_SYNC`）；`stopping` 则返回；`log("服务器白名单已热同步：" + (message 空 ? "OK" : message))`。
4. `app.startProxy()`（`LocalProxy` 监听 127.0.0.1:17890）；`stopping` 则 `app.stopProxy(); return;`。
5. `establishVpn()` 返回 false → `IOException("VPN 建立失败，请确认已允许 ShadowRelay 创建 VPN 连接")`。
6. `stopping` 则返回；`app.setVpnRunning(true)`；`app.clearError()`；`log("VPN 已启动：系统 HTTP 代理 127.0.0.1:17890；规则内域名走服务器，其余直连")`；`updateNotification("VPN 运行中 · " + cfg.domains.size() + " 条规则")`。
7. `catch (Exception e)`：`message` 取消息或类名；`log("启动失败：" + message)`；`app.setVpnError(message)`；`cleanup()`；`stopSelf()`。

> 关键顺序：**先 ping、再 syncRules、再 startProxy、最后 establish**；任何一步失败都 cleanup + 停止服务，不会留下半启动的代理/VPN。注意 `bootstrap` 的 ping/syncRules 不经过 `RelayApp` 的 `busy`/worker（与用户规则操作之间的并发见 `structure/android/RelayApp.md`）。

### `establishVpn()`（方案 A 核心）

```java
Builder builder = new Builder();
builder.setSession("ShadowRelay");
builder.setMtu(1500);
builder.addAddress("10.111.222.1", 32);
builder.addRoute("0.0.0.0", 0);
builder.addDisallowedApplication(getPackageName());
builder.setMetered(false);
builder.setBlocking(false);
builder.setHttpProxy(ProxyInfo.buildDirectProxy("127.0.0.1", LocalProxy.PORT));
ParcelFileDescriptor fd = builder.establish();
if (fd == null) return false;
tun = fd;
drainThread = new Thread(() -> {
    try (FileInputStream in = new FileInputStream(tun.getFileDescriptor())) {
        byte[] buffer = new byte[16384];
        while (!stopping && in.read(buffer) >= 0) { /* 方案 A 不解析原始 IP 包 */ }
    } catch (Exception ignored) { }
}, "sr-vpn-drain");
drainThread.start();
return true;
```

- `setHttpProxy(ProxyInfo.buildDirectProxy("127.0.0.1", 17890))` 是 Android 10（API 29）新增；它只是**推荐**给遵守系统代理的应用/浏览器。
- `addRoute("0.0.0.0", 0)` 让 VPN 成为默认网络（不遵守系统代理的 App 会因此无法联网）；`addDisallowedApplication(自身包名)` 让 ShadowRelay 自身不被 VPN 捕获（否则本地代理/到服务器的连接会回到 VPN）。
- `drainThread` 读取并丢弃 tun fd 数据（不解析 IP 报）；`stopping` 或 EOF/异常结束；用于保持 tun 打开与避免缓冲区堆积。
- `builder.establish()` 返回 null 表示未获授权/系统拒绝（`MainActivity` 应已用 `VpnService.prepare` 请求授权）；此时返回 false → bootstrap 抛错。

### `shutdown(String reason)` / `strippingStop()` / `cleanup()`

- `shutdown(reason)`：`stopping=true`、`serviceStarted=false`；`wasActive = app.isVpnRunning() || app.isVpnStarting()`；`cleanup()`；`app.setVpnRunning(false)`、`app.setVpnStarting(false)`；`wasActive` 时 `log(reason + "：VPN 已停止")`。
- `cleanup()`：`stopping=true`、`serviceStarted=false`；关闭 `tun`（置 null）；`app.stopProxy()`；`stopForeground(STOP_FOREGROUND_REMOVE)`（`RuntimeException` 忽略）。
- 注意：`stopping=true` 后 `drainThread` 的循环退出（其读可能仍阻塞直到 fd 关闭）；`bootstrap` 线程在关键步骤间检查 `stopping`。

### `onRevoke()` / `onDestroy()` / `onBind()`

- `onRevoke()`：系统撤销 VPN 权限时调用 → `shutdown("VPN 权限已被系统撤销")`、`stopSelf()`、`super.onRevoke()`。
- `onDestroy()`：记录 `wasActive`；`cleanup()`；`app.setVpnRunning(false)`、`setVpnStarting(false)`；`wasActive` 时 `log("VPN 服务已销毁")`；`super.onDestroy()`。
- `onBind(Intent)`：返回 `super.onBind(intent)`（VpnService 默认；本服务不 bind）。

### 通知

- `buildNotification(text)`：`PendingIntent.getActivity(... MainActivity.class, FLAG_UPDATE_CURRENT | FLAG_IMMUTABLE)`；`Notification.Builder(this, CHANNEL_ID)`（`setSmallIcon(R.drawable.ic_notification)`、标题“ShadowRelay”、内容 text、`setOngoing(true)`、`setOnlyAlertOnce(true)`、`setCategory(CATEGORY_SERVICE)`）。
- `startForegroundCompat(text)`：`Build.VERSION.SDK_INT >= 34` → `startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)`；否则普通 `startForeground(id, notification)`。
- `updateNotification(text)`：`NotificationManager.notify(NOTIFICATION_ID, ...)`。
- Android 13+ 通知权限（`POST_NOTIFICATIONS`）由 `MainActivity` 请求；拒绝不影响 VPN（通知可能不显示，但前台服务仍需通知对象）。

## 三、与 `MainActivity` 的交互

- `MainActivity.toggleVpn()`：若 `app.isVpnRunning() || app.isVpnStarting()` → `startService(new Intent(this, ShadowVpnService.class).setAction(ACTION_STOP))` 并 `log("正在断开 VPN…")`；否则未配置提示；`VpnService.prepare(this)` 非 null → `startActivityForResult(REQ_VPN)`；授权后 `launchVpn()` → `startForegroundService(new Intent(...).setAction(ACTION_START))`（同时 `app.setVpnStarting(true)`、`clearError()`、`log("正在启动 VPN…")`）。
- 授权被拒（`REQ_VPN` 非 `RESULT_OK`）：`app.setVpnStarting(false)`、`clearError()`、`log("未获得 VPN 权限")`、toast“必须允许 ShadowRelay 创建 VPN 连接才能代理全部浏览器”。
- 状态展示由 `RelayApp.stateJson()`（`vpnRunning/vpnStarting/latency/lastError` 等）驱动 WebView。

## 四、注意点与已知限制

1. **方案 A 只宣告系统 HTTP 代理**：不解析原始 IP 包；不遵守代理的 App 在 VPN 开启期间可能无法联网；不处理 UDP/QUIC/WebRTC。
2. **前台服务类型 specialUse**：Android 14+ 需要 `FOREGROUND_SERVICE_SPECIAL_USE` 权限与 subtype 声明（清单已配置）；Starting foreground service from background 可能被系统限制（必须由 `MainActivity` 前台启动）。
3. **`onStartCommand` 返回 `START_NOT_STICKY`**：进程被杀后系统不会自动重启 VPN 服务；需要用户重新打开应用启动。
4. **重复启动保护**：`serviceStarted` 或 `startThread` 存活时忽略新的 `ACTION_START`；`bootstrap` 期间的 `ACTION_STOP` 会设 `stopping`，`bootstrap` 在 ping/syncRules/startProxy/establish 各步骤后检查并退出/清理。
5. **已禁用自身包名**：`addDisallowedApplication(getPackageName())` 避免本机代理/隧道连接进入 VPN；debug 与 release 包名不同，但都使用自身 `getPackageName()`。
6. **`stopForeground(STOP_FOREGROUND_REMOVE)`** 移除通知；`cleanup` 由 `bootstrap` 失败、`shutdown`、`onDestroy` 调用（幂等：tun 置空、proxy.stop 幂等、stopForeground 捕获异常）。
7. **`syncRules` 在每次启动 VPN 时都会执行**：即使用户未修改规则，也会以本机整表覆盖服务器白名单（见 `structure/android/README.md` 的风险）。
8. **`RelayClient.ping`/`syncRules` 失败**：`bootstrap` catch → “启动失败：…”，`setVpnError` 后 `cleanup` + `stopSelf`；`stateJson.lastError` 显示在界面/toast。
9. **通知 `PendingIntent` 指向 `MainActivity`**（`FLAG_UPDATE_CURRENT | FLAG_IMMUTABLE`）；点击通知回到应用。
10. **无 `onTaskRemoved`/自动断开**：应用任务被划掉不自动停止 VPN（服务仍在运行）；需在 UI 断开或系统设置停止 VPN。
11. **错误信息不区分来源**：`RelayApp.setVpnError` 只设置文案；无法从状态中区分是 ping 还是 syncRules 失败（日志中有步骤记录）。
