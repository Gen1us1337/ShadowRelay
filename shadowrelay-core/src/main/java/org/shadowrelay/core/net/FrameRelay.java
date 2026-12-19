package org.shadowrelay.core.net;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import org.shadowrelay.protocol.Frame;
import org.shadowrelay.protocol.FrameIO;
import org.shadowrelay.protocol.Protocol;
import org.shadowrelay.protocol.ProtocolException;

/**
 * 在普通 TCP Socket 与 TLS 上的 ShadowRelay 帧流之间双向转发。
 *
 * <p>rawToFrames 方向读到 EOF 时发送 FIN；framesToRaw 方向收到 FIN 时对 raw 做半关闭
 * （shutdownOutput），另一方向仍可继续。任何异常会立即关闭两个 Socket，让另一协程退出。</p>
 */
public final class FrameRelay {
    public record Outcome(long rawToFramesBytes, long framesToRawBytes) {
    }

    private FrameRelay() {
    }

    public static Outcome relay(Socket raw, Socket framesSocket, DataInputStream framesIn,
                                OutputStream framesOut, int frameBytes, String label,
                                LongAdder rawToFramesCounter, LongAdder framesToRawCounter)
            throws IOException {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean aborted = new AtomicBoolean();
        Runnable abort = () -> {
            if (aborted.compareAndSet(false, true)) {
                closeQuietly(raw);
                closeQuietly(framesSocket);
            }
        };
        LongAdder rawToFramesBytes = new LongAdder();
        LongAdder framesToRawBytes = new LongAdder();
        CountDownLatch finished = new CountDownLatch(2);

        Thread rawReader = Thread.ofVirtual().name(label + "-raw-reader").unstarted(() -> {
            try {
                InputStream in = raw.getInputStream();
                byte[] buffer = new byte[frameBytes];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (n == 0) {
                        continue;
                    }
                    FrameIO.writeData(framesOut, buffer, 0, n);
                    rawToFramesBytes.add(n);
                    if (rawToFramesCounter != null) {
                        rawToFramesCounter.add(n);
                    }
                }
                FrameIO.writeFin(framesOut);
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
                abort.run();
            } finally {
                finished.countDown();
            }
        });

        Thread frameReader = Thread.ofVirtual().name(label + "-frame-reader").unstarted(() -> {
            try {
                OutputStream rawOut = raw.getOutputStream();
                while (true) {
                    Frame frame = FrameIO.read(framesIn, frameBytes);
                    switch (frame.type()) {
                        case Protocol.TYPE_DATA -> {
                            if (frame.payload().length > 0) {
                                rawOut.write(frame.payload());
                                rawOut.flush();
                                framesToRawBytes.add(frame.payload().length);
                                if (framesToRawCounter != null) {
                                    framesToRawCounter.add(frame.payload().length);
                                }
                            }
                        }
                        case Protocol.TYPE_FIN -> {
                            raw.shutdownOutput();
                            return;
                        }
                        case Protocol.TYPE_RST -> throw new IOException("对端重置连接"
                                + (frame.payload().length == 0 ? "" : ": " + FrameIO.decodeMessage(frame.payload())));
                        default -> throw new ProtocolException("数据阶段收到非法帧类型: " + frame.type());
                    }
                }
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
                abort.run();
            } finally {
                finished.countDown();
            }
        });

        rawReader.start();
        frameReader.start();
        try {
            finished.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            abort.run();
            throw new IOException("中继被中断", e);
        }
        Throwable error = failure.get();
        if (error != null) {
            if (error instanceof IOException io) {
                throw io;
            }
            throw new IOException("中继失败: " + error.getMessage(), error);
        }
        return new Outcome(rawToFramesBytes.sum(), framesToRawBytes.sum());
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}
