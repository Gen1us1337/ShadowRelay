package org.shadowrelay.client;

import java.awt.Desktop;
import java.net.URI;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import org.shadowrelay.core.log.Log;

/**
 * Relay Air 桌面应用入口：打开 {@link RelayController}、启动仅回环的
 * {@link RelayWebServer}，用 Edge app 窗口展示界面，等待用户关闭窗口或从界面退出，
 * 最后按“停止 Wintun 引擎 → 关闭本地代理 → 关闭控制连接”的顺序恢复系统网络。
 */
final class RelayApplication {
    private RelayApplication() {
    }

    static int run(Path configPath) throws Exception {
        RelayController controller = RelayController.open(configPath);
        CountDownLatch exit = new CountDownLatch(1);
        RelayWebServer web = new RelayWebServer(controller, exit::countDown);
        String url = web.appUrl();
        Log.info("Relay Air UI: " + url);
        System.out.println("ShadowRelay Relay Air UI: " + url);
        Path profileDir = controller.configDir().resolve("edge-ui-profile");
        Process edge = null;
        if (!Boolean.getBoolean("shadowrelay.noUi")) {
            edge = RelayEdgeLauncher.launch(url, profileDir);
            if (edge == null) {
                try {
                    if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                        Desktop.getDesktop().browse(URI.create(url));
                    }
                } catch (Exception e) {
                    Log.warn("无法自动打开浏览器，请手动访问：" + url);
                }
            }
        }
        final Process edgeProcess = edge;
        AtomicBoolean disposed = new AtomicBoolean();
        Runnable dispose = () -> {
            if (!disposed.compareAndSet(false, true)) {
                return;
            }
            if (edgeProcess != null && edgeProcess.isAlive()) {
                edgeProcess.destroy();
            }
            try {
                web.close();
            } catch (RuntimeException e) {
                Log.warn("关闭本机 UI 服务失败：" + e.getMessage());
            }
            try {
                controller.close();
            } catch (RuntimeException e) {
                Log.warn("关闭控制器失败：" + e.getMessage());
            }
            exit.countDown();
        };
        Thread hook = new Thread(dispose, "shadowrelay-relay-shutdown");
        Runtime.getRuntime().addShutdownHook(hook);
        if (edgeProcess != null) {
            edgeProcess.onExit().thenRun(exit::countDown);
        }
        if (Boolean.getBoolean("shadowrelay.noUi")) {
            System.out.println("shadowrelay.noUi=true：界面服务保持运行，直到 /api/quit 或进程被终止");
        }
        try {
            exit.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            dispose.run();
            try {
                Runtime.getRuntime().removeShutdownHook(hook);
            } catch (IllegalStateException ignored) {
            }
        }
        return 0;
    }
}
