package org.shadowrelay.core.log;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 极简结构化日志。只记录连接元数据，调用方不得传入令牌、载荷或完整证书内容。
 */
public final class Log {
    public enum Level {
        DEBUG, INFO, WARN, ERROR
    }

    @FunctionalInterface
    public interface Listener {
        void onLog(Level level, String line);
    }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss");
    private static final Object WRITE_LOCK = new Object();
    private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile Level threshold = Level.INFO;
    private static volatile BufferedWriter fileWriter;
    private static volatile Path currentFile;
    private static final long ROTATE_BYTES = 2L * 1024 * 1024;

    private Log() {
    }

    public static void addListener(Listener listener) {
        LISTENERS.add(listener);
    }

    public static void removeListener(Listener listener) {
        LISTENERS.remove(listener);
    }

    public static void configure(String level, Path file) {
        threshold = parseLevel(level);
        synchronized (WRITE_LOCK) {
            closeWriter();
            if (file != null) {
                try {
                    Path absolute = file.toAbsolutePath();
                    if (absolute.getParent() != null) {
                        Files.createDirectories(absolute.getParent());
                    }
                    if (Files.exists(absolute) && Files.size(absolute) > ROTATE_BYTES) {
                        Files.move(absolute, absolute.resolveSibling(absolute.getFileName() + ".1"),
                                StandardCopyOption.REPLACE_EXISTING);
                    }
                    fileWriter = Files.newBufferedWriter(absolute, StandardCharsets.UTF_8,
                            StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                    currentFile = absolute;
                } catch (IOException e) {
                    fileWriter = null;
                    currentFile = null;
                    System.err.println("[ShadowRelay] 无法打开日志文件: " + e.getMessage());
                }
            }
        }
    }

    public static Path currentFile() {
        return currentFile;
    }

    public static void debug(String message) {
        write(Level.DEBUG, message);
    }

    public static void info(String message) {
        write(Level.INFO, message);
    }

    public static void warn(String message) {
        write(Level.WARN, message);
    }

    public static void error(String message) {
        write(Level.ERROR, message);
    }

    private static void write(Level level, String message) {
        if (level.ordinal() < threshold.ordinal()) {
            return;
        }
        String safe = message == null ? "" : message.replace('\r', ' ').replace('\n', ' ');
        String line = LocalDateTime.now().format(TIME) + " [" + String.format(Locale.ROOT, "%-5s", level.name())
                + "] " + safe;
        synchronized (WRITE_LOCK) {
            if (fileWriter != null) {
                try {
                    fileWriter.write(line);
                    fileWriter.newLine();
                    fileWriter.flush();
                } catch (IOException ignored) {
                    // 日志失败不能影响转发。
                }
            }
        }
        for (Listener listener : LISTENERS) {
            try {
                listener.onLog(level, line);
            } catch (RuntimeException ignored) {
                // 监听器异常不能影响其他监听器或转发线程。
            }
        }
        if (level.ordinal() >= Level.INFO.ordinal()) {
            synchronized (WRITE_LOCK) {
                System.out.println(line);
            }
        }
    }

    public static Level parseLevel(String value) {
        if (value == null) {
            return Level.INFO;
        }
        try {
            return Level.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("日志级别必须是 DEBUG / INFO / WARN / ERROR");
        }
    }

    private static void closeWriter() {
        if (fileWriter != null) {
            try {
                fileWriter.close();
            } catch (IOException ignored) {
            }
            fileWriter = null;
        }
    }
}
