package org.shadowrelay.platform.windows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WindowsSystemProxyTest {
    private static final String KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings";
    private static final String NAME = "AutoConfigURL";
    private static final String PAC = "http://127.0.0.1:17890/proxy.pac";
    private static final String EXTERNAL = "http://127.0.0.1:9/external.pac";

    @Test
    void applyIsIdempotentRestoreClearsAndNeverClobbersExternalChange(@TempDir Path dir) throws Exception {
        Assumptions.assumeTrue("true".equalsIgnoreCase(System.getenv("SHADOWRELAY_WINPROXY_TEST")),
                "Set SHADOWRELAY_WINPROXY_TEST=true to run the registry test");
        Assumptions.assumeTrue(System.getProperty("os.name", "").toLowerCase().contains("win"));
        String before = query();
        Path state = dir.resolve("proxy-state.properties");
        WindowsSystemProxy proxy = new WindowsSystemProxy(state);
        try {
            proxy.applyPac(PAC);
            assertEquals(PAC, query(), "注册表 AutoConfigURL 应指向本地 PAC");
            assertTrue(Files.exists(state), "应保存原代理设置快照");
            proxy.applyPac(PAC);
            assertEquals(PAC, query());

            proxy.restore();
            assertEquals(before, query(), "恢复后应与测试前的 AutoConfigURL 一致");
            assertFalse(Files.exists(state), "恢复后应删除快照状态文件");

            proxy.applyPac(PAC);
            assertEquals(PAC, query());
            set(EXTERNAL);
            proxy.restore();
            assertEquals(EXTERNAL, query(), "其它程序改写后，restore 不得覆盖新值");
            assertFalse(Files.exists(state));
        } finally {
            restoreExternal(before);
        }
    }

    private static String query() throws Exception {
        Process process = new ProcessBuilder("reg.exe", "query", KEY, "/v", NAME)
                .redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), Charset.defaultCharset());
        int exit = process.waitFor();
        if (exit != 0) {
            return null;
        }
        Pattern pattern = Pattern.compile("^\\s*AutoConfigURL\\s+REG_\\w+\\s+(.*)$");
        for (String line : output.split("\\R")) {
            Matcher matcher = pattern.matcher(line);
            if (matcher.matches()) {
                return matcher.group(1).trim();
            }
        }
        return null;
    }

    private static void set(String value) throws Exception {
        Process process = new ProcessBuilder("reg.exe", "add", KEY, "/v", NAME, "/t", "REG_SZ",
                "/d", value, "/f").redirectErrorStream(true).start();
        process.getInputStream().readAllBytes();
        if (process.waitFor() != 0) {
            throw new IOException("reg add 失败");
        }
    }

    private static void delete() throws Exception {
        Process process = new ProcessBuilder("reg.exe", "delete", KEY, "/v", NAME, "/f")
                .redirectErrorStream(true).start();
        process.getInputStream().readAllBytes();
        process.waitFor();
    }

    private static void restoreExternal(String before) throws Exception {
        if (before == null) {
            delete();
        } else {
            set(before);
        }
    }
}
