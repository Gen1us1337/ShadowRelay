package org.shadowrelay.android;

import java.io.Closeable;
import java.io.IOException;

/** 本地代理的上游：要么是 ShadowRelay TLS 隧道，要么是直连 Socket。 */
interface Remote extends Closeable {
    int read(byte[] buffer, int offset, int max) throws IOException;

    void write(byte[] buffer, int offset, int length) throws IOException;

    void shutdownOutput() throws IOException;
}
