package org.shadowrelay.client;

import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import javax.swing.JOptionPane;
import org.shadowrelay.core.log.Log;

/** 客户端入口：Windows 默认图形界面；Linux 默认终端菜单；支持 --ui/--menu/--restore-proxy。 */
public final class Main {
    public static final String VERSION = "0.3.0";

    private Main() {
    }

    public static void main(String[] args) {
        int code = run(args);
        if (code != 0) {
            System.exit(code);
        }
    }

    static int run(String[] args) {
        Path configPath = AppPaths.defaultClientConfig();
        boolean forceUi = false;
        boolean forceMenu = false;
        boolean restoreOnly = false;
        try {
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--config" -> {
                        if (i + 1 >= args.length) {
                            System.err.println("--config 缺少路径");
                            return 2;
                        }
                        configPath = Path.of(args[++i]);
                    }
                    case "--ui" -> forceUi = true;
                    case "--menu", "--cli" -> forceMenu = true;
                    case "--restore-proxy" -> restoreOnly = true;
                    case "--version", "-V" -> {
                        System.out.println("ShadowRelay Client " + VERSION);
                        return 0;
                    }
                    case "--help", "-h" -> {
                        printHelp();
                        return 0;
                    }
                    default -> {
                        System.err.println("未知参数：" + args[i]);
                        printHelp();
                        return 2;
                    }
                }
            }
        } catch (RuntimeException e) {
            System.err.println("参数错误：" + e.getMessage());
            return 2;
        }
        boolean headless = GraphicsEnvironment.isHeadless();
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        boolean gui = forceUi || (!forceMenu && os.contains("win") && !headless);
        if (forceUi && headless) {
            System.err.println("当前环境没有桌面图形界面，请使用 --menu 终端模式。");
            return 2;
        }
        try {
            if (restoreOnly) {
                // 旧版会写入系统代理/PAC；新入口不再写系统代理，但保留清理命令以兼容升级。
                ClientApp app = ClientApp.open(configPath);
                app.cleanupStaleProxy();
                app.close();
                return 0;
            }
            if (gui) {
                return RelayApplication.run(configPath);
            }
            ClientApp app = ClientApp.open(configPath);
            Runtime.getRuntime().addShutdownHook(new Thread(app::close, "shadowrelay-client-shutdown"));
            new ClientTerminal(app).run();
            app.close();
            return 0;
        } catch (Exception e) {
            String message = e.getMessage() == null || e.getMessage().isBlank()
                    ? e.getClass().getSimpleName() : e.getMessage();
            System.err.println("ShadowRelay 启动失败：" + message);
            if (gui && !headless) {
                try {
                    JOptionPane.showMessageDialog(null, "ShadowRelay 启动失败：\n" + message,
                            "ShadowRelay", JOptionPane.ERROR_MESSAGE);
                } catch (Throwable ignored) {
                }
            }
            return 2;
        }
    }

    private static void printHelp() {
        System.out.println("ShadowRelay Client " + VERSION);
        System.out.println("用法：shadowrelay-client [--config <client.json>] [--ui | --menu]");
        System.out.println("  --ui             强制使用图形界面（需要桌面环境）");
        System.out.println("  --menu, --cli    使用终端交互菜单");
        System.out.println("  --restore-proxy  清除残留且仍属于 ShadowRelay 的系统代理设置");
        System.out.println("  --config <路径>  自定义配置文件路径");
        System.out.println("  --version | --help");
        System.out.println("默认配置：Windows %APPDATA%\\ShadowRelay\\client.json；Linux ~/.config/shadowrelay/client.json");
    }
}
