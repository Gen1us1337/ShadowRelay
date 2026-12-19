package org.shadowrelay.platform.windows;

import java.io.IOException;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Arena;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Optional;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.shadowrelay.platform.SystemProxyController;

/**
 * Windows 每用户系统自动代理（PAC）。
 *
 * <p>只修改 HKCU 下的 AutoConfigURL，不需要管理员权限。设置前把原值快照到状态文件；
 * 恢复时仅当当前值仍是 ShadowRelay 写入的 PAC 时才还原，避免覆盖用户或其它代理软件的新设置。
 * 最后通过 WinInet 的 InternetSetOptionW 通知系统设置已变化。</p>
 */
public final class WindowsSystemProxy implements SystemProxyController {
    private static final String REG_KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings";
    private static final String VALUE_NAME = "AutoConfigURL";
    private static final int INTERNET_OPTION_SETTINGS_CHANGED = 39;
    private static final int INTERNET_OPTION_REFRESH = 37;
    private final Path stateFile;

    public WindowsSystemProxy(Path stateFile) {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (!os.contains("win")) {
            throw new UnsupportedOperationException("WindowsSystemProxy 只能在 Windows 上使用");
        }
        this.stateFile = stateFile.toAbsolutePath().normalize();
    }

    @Override
    public String displayName() {
        return "Windows 系统自动代理";
    }

    @Override
    public boolean supportsAutomaticProxy() {
        return true;
    }

    @Override
    public synchronized void applyPac(String pacUrl) throws IOException {
        if (pacUrl == null || !pacUrl.startsWith("http://127.0.0.1:")) {
            throw new IOException("PAC 地址必须是本机回环 HTTP 地址");
        }
        // 每次连接使用带时间戳的 PAC URL，避免 Edge/Chromium 缓存“PAC 获取失败”或旧 PAC 后一直直连。
        // 本地代理按路径匹配 /proxy.pac，忽略查询参数，因此无需修改服务端。
        String appliedUrl = pacUrl + (pacUrl.contains("?") ? "&" : "?") + "v=" + System.currentTimeMillis();
        RegValue current = queryAutoConfigUrl();
        ProxyState oldState = readState().orElse(null);
        RegValue previous;
        if (oldState != null && current.exists && oldState.appliedPac.equals(current.value)) {
            // 上一次运行异常退出后残留的仍是我们的设置：沿用更早保存的原始值。
            previous = new RegValue(oldState.previousExists, oldState.previousValue);
        } else if (current.exists && isOwnPacUrl(current.value, pacUrl)) {
            // 历史版本崩溃/异常退出遗留的 ShadowRelay PAC（没有状态快照）：不能把它当成用户原设置，
            // 否则断开时会把这个已失效的本地 URL 写回注册表，导致浏览器长期直连/呈不可用状态。
            previous = new RegValue(false, "");
        } else {
            previous = current;
        }
        setAutoConfigUrl(appliedUrl);
        ProxyState state = new ProxyState(previous.exists, previous.value, appliedUrl, Instant.now().toString());
        writeState(state);
        notifyWinInet();
    }

    private static boolean isOwnPacUrl(String value, String basePacUrl) {
        return value != null && (value.equals(basePacUrl) || value.startsWith(basePacUrl + "?"));
    }

    @Override
    public synchronized void restore() throws IOException {
        Optional<ProxyState> saved = readState();
        if (saved.isEmpty()) {
            return;
        }
        ProxyState state = saved.get();
        RegValue current = queryAutoConfigUrl();
        if (current.exists && state.appliedPac.equals(current.value)) {
            if (state.previousExists) {
                setAutoConfigUrl(state.previousValue == null ? "" : state.previousValue);
            } else {
                deleteAutoConfigUrl();
            }
            notifyWinInet();
        }
        // 如果当前值已经不是我们的 PAC，说明用户或其它程序做了新设置，保持原样。
        Files.deleteIfExists(stateFile);
    }

    private record RegValue(boolean exists, String value) {
    }

    private static final class ProxyState {
        boolean previousExists;
        String previousValue = "";
        String appliedPac = "";
        String appliedAt = "";

        ProxyState() {
        }

        ProxyState(boolean previousExists, String previousValue, String appliedPac, String appliedAt) {
            this.previousExists = previousExists;
            this.previousValue = previousValue == null ? "" : previousValue;
            this.appliedPac = appliedPac;
            this.appliedAt = appliedAt;
        }
    }

    private RegValue queryAutoConfigUrl() throws IOException {
        Process process = new ProcessBuilder("reg.exe", "query", REG_KEY, "/v", VALUE_NAME)
                .redirectErrorStream(true).start();
        String output;
        int exit;
        try {
            output = new String(process.getInputStream().readAllBytes(), Charset.defaultCharset());
            exit = process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("读取 Windows 代理设置被中断", e);
        }
        if (exit != 0) {
            return new RegValue(false, "");
        }
        Pattern pattern = Pattern.compile("^\\s*AutoConfigURL\\s+REG_\\w+\\s+(.*)$");
        for (String line : output.split("\\R")) {
            Matcher matcher = pattern.matcher(line);
            if (matcher.matches()) {
                return new RegValue(true, matcher.group(1).trim());
            }
        }
        return new RegValue(false, "");
    }

    private void setAutoConfigUrl(String value) throws IOException {
        runReg("add", REG_KEY, "/v", VALUE_NAME, "/t", "REG_SZ", "/d", value, "/f");
    }

    private void deleteAutoConfigUrl() throws IOException {
        runReg("delete", REG_KEY, "/v", VALUE_NAME, "/f");
    }

    private void runReg(String... arguments) throws IOException {
        String[] command = new String[arguments.length + 1];
        command[0] = "reg.exe";
        System.arraycopy(arguments, 0, command, 1, arguments.length);
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output;
        int exit;
        try {
            output = new String(process.getInputStream().readAllBytes(), Charset.defaultCharset());
            exit = process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("修改 Windows 代理设置被中断", e);
        }
        if (exit != 0) {
            throw new IOException("无法修改 Windows 系统代理设置（reg.exe 退出码 " + exit + "）");
        }
    }

    private Optional<ProxyState> readState() {
        if (!Files.exists(stateFile)) {
            return Optional.empty();
        }
        Properties properties = new Properties();
        try (java.io.Reader reader = Files.newBufferedReader(stateFile, StandardCharsets.UTF_8)) {
            properties.load(reader);
            ProxyState state = new ProxyState();
            state.previousExists = Boolean.parseBoolean(properties.getProperty("previousExists", "false"));
            state.previousValue = properties.getProperty("previousValue", "");
            state.appliedPac = properties.getProperty("appliedPac", "");
            state.appliedAt = properties.getProperty("appliedAt", "");
            if (state.appliedPac.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(state);
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    private void writeState(ProxyState state) throws IOException {
        if (stateFile.getParent() != null) {
            Files.createDirectories(stateFile.getParent());
        }
        Properties properties = new Properties();
        properties.setProperty("previousExists", Boolean.toString(state.previousExists));
        properties.setProperty("previousValue", state.previousValue == null ? "" : state.previousValue);
        properties.setProperty("appliedPac", state.appliedPac);
        properties.setProperty("appliedAt", state.appliedAt == null ? "" : state.appliedAt);
        Path tmp = stateFile.resolveSibling(stateFile.getFileName() + ".tmp");
        try (java.io.Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
            properties.store(writer, "ShadowRelay system proxy snapshot");
        }
        try {
            Files.move(tmp, stateFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** 通过 JDK FFM 调用 WinInet，通知 Edge/IE 重新加载代理配置（失败时抛出以便用户看到）。 */
    private static void notifyWinInet() throws IOException {
        try {
            Linker linker = Linker.nativeLinker();
            // WinInet 未必已经被当前进程加载，必须显式按库名查找，而不能只查 defaultLookup。
            SymbolLookup wininet = SymbolLookup.libraryLookup("wininet", Arena.global());
            MemorySegment symbol = wininet.find("InternetSetOptionW")
                    .orElseThrow(() -> new IOException("WinInet 缺少 InternetSetOptionW"));
            MethodHandle call = linker.downcallHandle(symbol, FunctionDescriptor.of(
                    ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                    ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            int changed = (int) call.invokeExact(MemorySegment.NULL, INTERNET_OPTION_SETTINGS_CHANGED,
                    MemorySegment.NULL, 0);
            int refresh = (int) call.invokeExact(MemorySegment.NULL, INTERNET_OPTION_REFRESH,
                    MemorySegment.NULL, 0);
            if (changed == 0 || refresh == 0) {
                throw new IOException("WinInet 通知代理设置更新失败");
            }
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            throw new IOException("无法通知 Windows 刷新代理设置：" + t.getMessage(), t);
        }
    }
}
