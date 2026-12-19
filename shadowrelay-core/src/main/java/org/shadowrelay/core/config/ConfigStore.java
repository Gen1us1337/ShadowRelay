package org.shadowrelay.core.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Optional;

/** JSON 配置的读写。先写临时文件并刷盘，再保留 .bak，最后原子替换。 */
public final class ConfigStore<T> {
    private final Class<T> type;
    private final Path path;

    public ConfigStore(Class<T> type, Path path) {
        this.type = type;
        this.path = path.toAbsolutePath().normalize();
    }

    public Path path() {
        return path;
    }

    public Optional<T> load() throws IOException {
        if (!Files.exists(path)) {
            return Optional.empty();
        }
        String json = Files.readString(path, StandardCharsets.UTF_8);
        try {
            T value = JsonSupport.mapper().readValue(json, type);
            if (value == null) {
                throw new IOException("配置文件为空: " + path);
            }
            return Optional.of(value);
        } catch (JsonProcessingException e) {
            String where = e.getLocation() == null ? ""
                    : "（第 " + e.getLocation().getLineNr() + " 行，第 " + e.getLocation().getColumnNr() + " 列）";
            throw new IOException("配置文件格式错误" + where + "，请检查 " + path + ": "
                    + e.getOriginalMessage(), e);
        }
    }

    public void save(T value) throws IOException {
        byte[] json = (JsonSupport.mapper().writerWithDefaultPrettyPrinter().writeValueAsString(value)
                + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
        writeAtomic(path, json);
    }

    public static void writeAtomic(Path target, byte[] bytes) throws IOException {
        Path absolute = target.toAbsolutePath().normalize();
        Path parent = absolute.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = absolute.resolveSibling(absolute.getFileName() + ".tmp");
        try (FileChannel channel = FileChannel.open(tmp, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
        if (Files.exists(absolute)) {
            Files.copy(absolute, absolute.resolveSibling(absolute.getFileName() + ".bak"),
                    StandardCopyOption.REPLACE_EXISTING);
        }
        try {
            Files.move(tmp, absolute, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, absolute, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static void writeTextAtomic(Path target, String text) throws IOException {
        writeAtomic(target, text.getBytes(StandardCharsets.UTF_8));
    }
}
