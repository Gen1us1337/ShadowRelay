package org.shadowrelay.client;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

/** 生成多尺寸 PNG 与 Windows .ico（PNG 压缩条目，Vista+ 支持），供 jpackage 使用。 */
public final class IconExport {
    private IconExport() {
    }

    public static void main(String[] args) throws Exception {
        Path outDir = Path.of(args[0]).toAbsolutePath();
        Path icoFile = Path.of(args[1]).toAbsolutePath();
        Files.createDirectories(outDir);
        if (icoFile.getParent() != null) {
            Files.createDirectories(icoFile.getParent());
        }
        int[] sizes = {256, 128, 64, 48, 32, 24, 16};
        List<byte[]> pngs = new ArrayList<>();
        for (int size : sizes) {
            BufferedImage image = MascotAssets.appIcon(size);
            ImageIO.write(image, "png", outDir.resolve("icon-" + size + ".png").toFile());
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            ImageIO.write(image, "png", bytes);
            pngs.add(bytes.toByteArray());
        }
        int count = sizes.length;
        int headerSize = 6 + 16 * count;
        int total = headerSize;
        for (byte[] png : pngs) {
            total += png.length;
        }
        ByteBuffer buffer = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        buffer.putShort((short) 0);
        buffer.putShort((short) 1);
        buffer.putShort((short) count);
        int offset = headerSize;
        for (int i = 0; i < count; i++) {
            int size = sizes[i];
            buffer.put((byte) (size == 256 ? 0 : size));
            buffer.put((byte) (size == 256 ? 0 : size));
            buffer.put((byte) 0);
            buffer.put((byte) 0);
            buffer.putShort((short) 1);
            buffer.putShort((short) 32);
            buffer.putInt(pngs.get(i).length);
            buffer.putInt(offset);
            offset += pngs.get(i).length;
        }
        for (byte[] png : pngs) {
            buffer.put(png);
        }
        Files.write(icoFile, buffer.array());
        System.out.println("ICO written: " + icoFile + " (" + total + " bytes)");
    }
}
