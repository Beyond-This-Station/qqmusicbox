package com.qqmusicbox.client;

import java.io.IOException;
import java.io.InputStream;

/**
 * A byte buffer that is filled by the network thread while the decoder reads it, so playback can
 * start before the whole song arrived.
 */
public final class GrowingAudio {

    private final byte[] data;
    private int length;
    private boolean closed;

    public GrowingAudio(int totalBytes) {
        this.data = new byte[Math.max(0, totalBytes)];
    }

    public synchronized void write(int offset, byte[] src) {
        if (closed || src == null || src.length == 0) return;
        if (offset < 0 || offset >= data.length) return;
        int n = Math.min(src.length, data.length - offset);
        System.arraycopy(src, 0, data, offset, n);
        length = Math.max(length, offset + n);
        notifyAll();
    }

    public synchronized int length() {
        return length;
    }

    public int total() {
        return data.length;
    }

    public synchronized boolean complete() {
        return length >= data.length;
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    public synchronized void close() {
        closed = true;
        notifyAll();
    }

    /** Blocking read at an absolute position. Returns -1 when closed or the stream ended. */
    public synchronized int read(int pos, byte[] dst, int off, int len) {
        long deadline = System.currentTimeMillis() + 20_000L;
        while (true) {
            if (closed) return -1;
            if (pos < length) {
                int n = Math.min(len, length - pos);
                System.arraycopy(data, pos, dst, off, n);
                return n;
            }
            if (pos >= data.length && data.length > 0) return -1;
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) return -1;
            try {
                wait(Math.min(250L, left));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return -1;
            }
        }
    }

    /** Sequential view used by the MP3 decoder. */
    public InputStream stream() {
        return new InputStream() {
            private int pos;

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                int n = read(one, 0, 1);
                return n <= 0 ? -1 : one[0] & 0xFF;
            }

            @Override
            public int read(byte[] b, int off, int len) {
                if (len == 0) return 0;
                int n = GrowingAudio.this.read(pos, b, off, len);
                if (n > 0) pos += n;
                return n;
            }
        };
    }
}
