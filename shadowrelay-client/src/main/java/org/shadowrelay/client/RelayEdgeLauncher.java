package org.shadowrelay.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 用本机 Microsoft Edge 的 app 模式显示 Relay Air 本机 UI。
 *
 * <p>使用独立 user-data-dir，不读写用户日常 Edge 配置；窗口关闭即退出 Edge，
 * 由 {@link RelayApplication} 监听进程结束并恢复 VPN。找不到 Edge 时返回 null，
 * 由调用方退回系统默认浏览器。</p>
 */
final class RelayEdgeLauncher {
    private RelayEdgeLauncher() {
    }

    static Process launch(String url, Path profileDir) {
        Path edge = findEdge();
        if (edge == null) {
            return null;
        }
        try {
            Files.createDirectories(profileDir);
            List<String> command = new ArrayList<>();
            command.add(edge.toString());
            command.add("--app=" + url);
            command.add("--user-data-dir=" + profileDir.toAbsolutePath());
            command.add("--no-first-run");
            command.add("--no-default-browser-check");
            command.add("--disable-features=msEdgeSidebarV2,msEdgeDiscover,msEdgeCopilot");
            command.add("--window-size=1440,920");
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            return builder.start();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static Path findEdge() {
        List<Path> candidates = new ArrayList<>();
        String pf86 = System.getenv("ProgramFiles(x86)");
        String pf = System.getenv("ProgramFiles");
        if (pf86 != null) {
            candidates.add(Path.of(pf86, "Microsoft", "Edge", "Application", "msedge.exe"));
        }
        if (pf != null) {
            candidates.add(Path.of(pf, "Microsoft", "Edge", "Application", "msedge.exe"));
        }
        candidates.add(Path.of("C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe"));
        candidates.add(Path.of("C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe"));
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        return null;
    }
}
