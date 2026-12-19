package org.shadowrelay.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.ProxyInfo;
import android.net.VpnService;
import android.os.Build;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;

/**
 * 方案 A：Android 10+ VpnService 宣告系统 HTTP 代理 127.0.0.1:17890。
 * 浏览器请求进入本地代理后：规则内域名走 ShadowRelay 隧道，其余在手机端直连。
 */
public class ShadowVpnService extends VpnService {
    static final String ACTION_START = "org.shadowrelay.android.action.START";
    static final String ACTION_STOP = "org.shadowrelay.android.action.STOP";
    private static final String CHANNEL_ID = "shadowrelay_vpn";
    private static final int NOTIFICATION_ID = 7;

    private ParcelFileDescriptor tun;
    private Thread startThread;
    private Thread drainThread;
    private volatile boolean stopping;
    private volatile boolean serviceStarted;

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "ShadowRelay VPN",
                    NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("ShadowRelay VPN 本地代理运行状态");
            channel.setShowBadge(false);
            nm.createNotificationChannel(channel);
        }
        RelayApp.get(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            shutdown("已断开连接");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (serviceStarted || (startThread != null && startThread.isAlive())) {
            return START_NOT_STICKY;
        }
        startForegroundCompat("正在连接 ShadowRelay…");
        stopping = false;
        serviceStarted = true;
        RelayApp app = RelayApp.get(this);
        app.setVpnStarting(true);
        app.clearError();
        startThread = new Thread(this::bootstrap, "sr-vpn-start");
        startThread.start();
        return START_NOT_STICKY;
    }

    private void bootstrap() {
        RelayApp app = RelayApp.get(this);
        try {
            RelayConfig cfg = app.config();
            if (!cfg.isConfigured()) {
                throw new IOException("请先导入 client-bootstrap.json");
            }
            app.log("正在验证节点 TLS 证书指纹与令牌…");
            long latency = RelayClient.ping(cfg);
            if (stopping) {
                return;
            }
            app.setLatency(latency);
            app.log("节点可用：TLS 1.3 指纹与令牌验证通过，延迟约 " + latency + " ms");
            String syncMessage = RelayClient.syncRules(cfg);
            if (stopping) {
                return;
            }
            app.log("服务器白名单已热同步：" + (syncMessage == null || syncMessage.trim().isEmpty() ? "OK" : syncMessage));
            app.startProxy();
            if (stopping) {
                app.stopProxy();
                return;
            }
            if (!establishVpn()) {
                throw new IOException("VPN 建立失败，请确认已允许 ShadowRelay 创建 VPN 连接");
            }
            if (stopping) {
                return;
            }
            app.setVpnRunning(true);
            app.clearError();
            app.log("VPN 已启动：系统 HTTP 代理 127.0.0.1:" + LocalProxy.PORT
                    + "；规则内域名走服务器，其余直连");
            updateNotification("VPN 运行中 · " + cfg.domains.size() + " 条规则");
        } catch (Exception e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            app.log("启动失败：" + message);
            app.setVpnError(message);
            cleanup();
            stopSelf();
        }
    }

    private boolean establishVpn() throws Exception {
        Builder builder = new Builder();
        builder.setSession("ShadowRelay");
        builder.setMtu(1500);
        builder.addAddress("10.111.222.1", 32);
        builder.addRoute("0.0.0.0", 0);
        builder.addDisallowedApplication(getPackageName());
        builder.setMetered(false);
        builder.setBlocking(false);
        // 方案 A 核心：把本机 HTTP 代理作为 VPN 网络的推荐代理宣告给遵守系统代理的应用/浏览器。
        builder.setHttpProxy(ProxyInfo.buildDirectProxy("127.0.0.1", LocalProxy.PORT));
        ParcelFileDescriptor fd = builder.establish();
        if (fd == null) {
            return false;
        }
        tun = fd;
        drainThread = new Thread(() -> {
            try (FileInputStream in = new FileInputStream(tun.getFileDescriptor())) {
                byte[] buffer = new byte[16384];
                while (!stopping && in.read(buffer) >= 0) {
                    // 方案 A 不解析原始 IP 包；遵守 HTTP 代理的浏览器请求直接到本地代理。
                }
            } catch (Exception ignored) {
            }
        }, "sr-vpn-drain");
        drainThread.start();
        return true;
    }

    private void shutdown(String reason) {
        strippingStop();
        RelayApp app = RelayApp.get(this);
        boolean wasActive = app.isVpnRunning() || app.isVpnStarting();
        cleanup();
        app.setVpnRunning(false);
        app.setVpnStarting(false);
        if (wasActive) {
            app.log(reason + "：VPN 已停止");
        }
    }

    private void strippingStop() {
        stopping = true;
        serviceStarted = false;
    }

    private void cleanup() {
        stopping = true;
        serviceStarted = false;
        if (tun != null) {
            try {
                tun.close();
            } catch (IOException ignored) {
            }
            tun = null;
        }
        RelayApp app = RelayApp.get(this);
        app.stopProxy();
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void onRevoke() {
        shutdown("VPN 权限已被系统撤销");
        stopSelf();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        boolean wasActive = RelayApp.get(this).isVpnRunning() || RelayApp.get(this).isVpnStarting();
        cleanup();
        RelayApp app = RelayApp.get(this);
        app.setVpnRunning(false);
        app.setVpnStarting(false);
        if (wasActive) {
            app.log("VPN 服务已销毁");
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return super.onBind(intent);
    }

    private Notification buildNotification(String text) {
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("ShadowRelay")
                .setContentText(text)
                .setContentIntent(contentIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .build();
    }

    private void startForegroundCompat(String text) {
        Notification notification = buildNotification(text);
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void updateNotification(String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            nm.notify(NOTIFICATION_ID, buildNotification(text));
        }
    }
}
