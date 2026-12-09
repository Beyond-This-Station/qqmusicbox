package com.qqmusicbox.client;

import com.qqmusicbox.ClientConfig;
import com.qqmusicbox.QQMusicBox;
import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.SampleBuffer;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.SourceDataLine;

/**
 * Decodes the MP3 the server streams in, runs the effect chain and writes the result to the sound
 * card. The line is opened lazily on the first decoded frame so rate / channel count always match
 * the actual file.
 */
public final class Mp3Player {

    private volatile boolean running;
    private Thread thread;
    private volatile float gain = 0.8f;
    private volatile SourceDataLine line;
    private volatile GrowingAudio audio;
    private volatile String label = "";
    private volatile float rate = 44100f;
    private volatile boolean fxEnabled = true;

    private final AudioFx fx = new AudioFx();

    public Mp3Player() {
        applyConfig();
    }

    /** Re-reads the effect settings; safe to call from the settings screen. */
    public void applyConfig() {
        ClientConfig cfg = ClientConfig.get();
        fxEnabled = cfg.fxEnabled;
        fx.configure(cfg, rate);
    }

    public synchronized void start(GrowingAudio source, long startWallClock, String trackLabel) {
        stop();
        this.audio = source;
        this.label = trackLabel;
        applyConfig();
        running = true;
        Thread t = new Thread(() -> run(source, startWallClock), "QQMusic-Player");
        t.setDaemon(true);
        thread = t;
        t.start();
    }

    public void stop() {
        running = false;
        SourceDataLine l = line;
        line = null;
        if (l != null) {
            try {
                l.stop();
                l.flush();
                l.close();
            } catch (Exception ignored) {
            }
        }
        Thread t = thread;
        thread = null;
        if (t != null) {
            t.interrupt();
        }
    }

    public boolean isRunning() {
        return running;
    }

    public void setGain(float g) {
        this.gain = Math.max(0f, Math.min(2f, g));
    }

    public float gain() {
        return gain;
    }

    private void run(GrowingAudio source, long startWallClock) {
        Bitstream bitstream = null;
        SourceDataLine out = null;
        try {
            long waitUntil = System.currentTimeMillis() + 20_000L;
            while (running && source.length() < 192 * 1024 && !source.complete()
                    && System.currentTimeMillis() < waitUntil) {
                Thread.sleep(50L);
            }

            bitstream = new Bitstream(source.stream());
            Decoder decoder = new Decoder();
            long skipSamples = -1;
            int channels = 2;

            while (running) {
                Header header;
                try {
                    header = bitstream.readFrame();
                } catch (Exception e) {
                    break;
                }
                if (header == null) break;

                SampleBuffer buf;
                try {
                    buf = (SampleBuffer) decoder.decodeFrame(header, bitstream);
                } finally {
                    bitstream.closeFrame();
                }
                if (buf == null) continue;

                short[] pcm = buf.getBuffer();
                int ch = Math.max(1, buf.getChannelCount());
                // JLayer reports the interleaved short count here, not frames per channel
                int frames = buf.getBufferLength() / ch;
                float hz = buf.getSampleFrequency();
                if (frames <= 0) continue;

                if (skipSamples < 0) {
                    channels = ch;
                    rate = hz > 1000 ? hz : 44100f;
                    fx.configure(ClientConfig.get(), rate);
                    long skipMs = Math.max(0L, System.currentTimeMillis() - startWallClock);
                    skipSamples = (long) (skipMs / 1000.0 * rate);
                }

                int firstFrame = 0;
                if (skipSamples > 0) {
                    long skip = Math.min(skipSamples, frames);
                    firstFrame = (int) skip;
                    skipSamples -= skip;
                    if (firstFrame >= frames) continue;
                }

                if (out == null) {
                    AudioFormat format = new AudioFormat(rate, 16, channels, true, false);
                    DataLine.Info info = new DataLine.Info(SourceDataLine.class, format);
                    out = (SourceDataLine) AudioSystem.getLine(info);
                    int blockBytes = Math.max(2048, (int) (rate / 10) * channels * 2);
                    out.open(format, blockBytes * 3);
                    out.start();
                    line = out;
                }

                int usedFrames = frames - firstFrame;
                short[] block = new short[usedFrames * channels];
                for (int i = 0; i < usedFrames; i++) {
                    for (int c = 0; c < channels; c++) {
                        int idx = (firstFrame + i) * channels + c;
                        if (idx >= pcm.length) continue;
                        block[i * channels + c] = pcm[idx];
                    }
                }

                if (fxEnabled) {
                    fx.process(block, usedFrames, channels);
                }

                byte[] bytes = new byte[block.length * 2];
                float g = gain;
                for (int i = 0; i < block.length; i++) {
                    int v = (int) (block[i] * g);
                    if (v > 32767) v = 32767;
                    if (v < -32768) v = -32768;
                    bytes[i * 2] = (byte) v;
                    bytes[i * 2 + 1] = (byte) (v >> 8);
                }
                if (!running) break;
                out.write(bytes, 0, bytes.length);
            }
        } catch (Exception e) {
            if (running) {
                QQMusicBox.LOG.warn("[QQMusic] 播放中断 ({}): {}", label, e.toString());
            }
        } finally {
            running = false;
            line = null;
            if (out != null) {
                try {
                    out.drain();
                    out.stop();
                    out.close();
                } catch (Exception ignored) {
                }
            }
            if (bitstream != null) {
                try {
                    bitstream.close();
                } catch (Exception ignored) {
                }
            }
        }
    }
}
