package org.shadowrelay.client;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import javax.swing.SwingUtilities;
import org.shadowrelay.core.log.Log;

/**
 * Relay Air 桌面应用入口：打开 {@link RelayController}，在 EDT 上创建原生
 * {@link RelayAirFrame}（Swing/Java2D，不依赖 Edge/WebView），等待窗口关闭后
 * 按“停止 Wintun 引擎 → 关闭本地代理 → 关闭控制连接”的顺序恢复系统网络。
 */
final class RelayApplication {
    private RelayApplication() {
    }

    static int run(Path configPath) throws Exception {
        RelayController controller = RelayController.open(configPath);
        if (Boolean.getBoolean("shadowrelay.noUi")) {
            // 测试/无头模式：不创建窗口，保持控制面存活直到进程被终止。
            Log.info("shadowrelay.noUi=true：原生界面未启动，后台保持运行");
            Thread hook = new Thread(controller::close, "shadowrelay-relay-shutdown");
            Runtime.getRuntime().addShutdownHook(hook);
            new CountDownLatch(1).await();
            return 0;
        }
        CountDownLatch exit = new CountDownLatch(1);
        Runnable onExit = exit::countDown;
        try {
            SwingUtilities.invokeAndWait(() -> {
                RelayAirTheme.install(controller.theme());
                RelayAirFrame frame = new RelayAirFrame(controller, onExit);
                frame.setVisible(true);
            });
        } catch (Exception e) {
            controller.close();
            throw e;
        }
        Log.info("Relay Air 原生界面已启动（Swing/Java2D，无浏览器依赖）");
        Thread hook = new Thread(() -> {
            try {
                controller.disconnect();
                controller.close();
            } catch (RuntimeException e) {
                Log.warn("关闭控制器失败：" + e.getMessage());
            }
        }, "shadowrelay-relay-shutdown");
        Runtime.getRuntime().addShutdownHook(hook);
        try {
            exit.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            try {
                Runtime.getRuntime().removeShutdownHook(hook);
            } catch (IllegalStateException ignored) {
            }
        }
        return 0;
    }
}
