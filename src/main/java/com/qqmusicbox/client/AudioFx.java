package com.qqmusicbox.client;

import com.qqmusicbox.ClientConfig;

/**
 * The built-in effect chain: 5-band EQ, stereo width, mono reverb, ping-pong delay,
 * a slow compressor and a soft limiter.
 * <p>
 * Everything is plain float DSP on the decoded PCM blocks, so it works on any machine and
 * costs next to nothing for a single music stream.
 */
public final class AudioFx {

    private static final float[] BAND_HZ = {60f, 250f, 1000f, 4000f, 12000f};

    private float sampleRate = 44100f;
    private float preamp = 1f;
    private float width = 1f;
    private float compAmount;
    private float reverbMix;
    private float delayMix;

    private final Band[] bands = new Band[BAND_HZ.length];

    // reverb (Schroeder: four combs + two allpass, mono send)
    private final float[][] combs = new float[4][];
    private final int[] combLen = new int[4];
    private final int[] combPos = new int[4];
    private final float[][] allpass = new float[2][];
    private final int[] apLen = new int[2];
    private final int[] apPos = new int[2];

    // ping-pong delay
    private float[] delayBuf;
    private int delayPos;
    private float delayFb = 0.35f;

    private float[] left = new float[2048];
    private float[] right = new float[2048];

    private float compEnv = 1f;

    public AudioFx() {
        for (int i = 0; i < bands.length; i++) bands[i] = new Band();
        configure(0, 0, 0, 0, 0, 0, 0, 0, 100, 0, 44100f);
    }

    private static final class Band {
        float b0, b1, b2, a1, a2;
        float[] x1 = new float[2], x2 = new float[2], y1 = new float[2], y2 = new float[2];

        float process(int ch, float x) {
            float y = b0 * x + b1 * x1[ch] + b2 * x2[ch] - a1 * y1[ch] - a2 * y2[ch];
            x2[ch] = x1[ch];
            x1[ch] = x;
            y2[ch] = y1[ch];
            y1[ch] = y;
            return y;
        }

        void peaking(float fs, float f0, float gainDb, float q) {
            double a = Math.pow(10, gainDb / 40.0);
            double w = 2 * Math.PI * f0 / fs;
            double alpha = Math.sin(w) / (2 * q);
            double cos = Math.cos(w);
            double b0 = 1 + alpha * a;
            double b1 = -2 * cos;
            double b2 = 1 - alpha * a;
            double a0 = 1 + alpha / a;
            double a1 = -2 * cos;
            double a2 = 1 - alpha / a;
            this.b0 = (float) (b0 / a0);
            this.b1 = (float) (b1 / a0);
            this.b2 = (float) (b2 / a0);
            this.a1 = (float) (a1 / a0);
            this.a2 = (float) (a2 / a0);
        }
    }

    public synchronized void configure(ClientConfig cfg, float fs) {
        configure(cfg.fxPreamp, cfg.fxBass, cfg.fxLow, cfg.fxMid, cfg.fxHigh, cfg.fxAir,
                cfg.fxReverb, cfg.fxDelay, cfg.fxWidth, cfg.fxComp, fs);
    }

    /** Values in dB / percent; separated from the config so the chain can be tested on its own. */
    public synchronized void configure(int preampDb, int bass, int low, int mid, int high, int air,
                                       int reverb, int delay, int widthPct, int comp, float fs) {
        sampleRate = fs > 1000 ? fs : 44100f;
        float[] gains = {bass, low, mid, high, air};
        for (int i = 0; i < bands.length; i++) {
            bands[i].peaking(sampleRate, BAND_HZ[i], Math.max(-15, Math.min(15, gains[i])), 1.0f);
        }
        preamp = (float) Math.pow(10, Math.max(-18, Math.min(18, preampDb)) / 20.0);
        width = Math.max(0, Math.min(200, widthPct)) / 100f;
        compAmount = Math.max(0, Math.min(100, comp)) / 100f;
        reverbMix = Math.max(0, Math.min(100, reverb)) / 100f * 0.6f;
        delayMix = Math.max(0, Math.min(100, delay)) / 100f * 0.5f;

        for (int i = 0; i < 4; i++) {
            combLen[i] = (int) (sampleRate * (0.0297f + i * 0.0041f));
            if (combs[i] == null || combs[i].length != combLen[i]) {
                combs[i] = new float[combLen[i]];
                combPos[i] = 0;
            }
        }
        for (int i = 0; i < 2; i++) {
            apLen[i] = (int) (sampleRate * (0.005f + i * 0.0017f));
            if (allpass[i] == null || allpass[i].length != apLen[i]) {
                allpass[i] = new float[apLen[i]];
                apPos[i] = 0;
            }
        }
        int dl = (int) (sampleRate * 0.31f);
        if (delayBuf == null || delayBuf.length != dl) {
            delayBuf = new float[dl];
            delayPos = 0;
        }
    }

    /** Processes one decoded block in place. */
    public synchronized void process(short[] pcm, int frames, int channels) {
        if (frames <= 0 || channels <= 0) return;
        if (left.length < frames) {
            left = new float[frames];
            right = new float[frames];
        }
        // ---- deinterleave + preamp + eq
        for (int i = 0; i < frames; i++) {
            float l = pcm[i * channels] / 32768f;
            float r = channels > 1 ? pcm[i * channels + 1] / 32768f : l;
            l *= preamp;
            r *= preamp;
            for (int b = 0; b < bands.length; b++) {
                l = bands[b].process(0, l);
                r = bands[b].process(1, r);
            }
            left[i] = l;
            right[i] = r;
        }

        // ---- stereo width (mid/side)
        if (Math.abs(width - 1f) > 0.01f) {
            for (int i = 0; i < frames; i++) {
                float m = (left[i] + right[i]) * 0.5f;
                float s = (left[i] - right[i]) * 0.5f * width;
                left[i] = m + s;
                right[i] = m - s;
            }
        }

        // ---- compressor (slow, on the block peak)
        if (compAmount > 0.01f) {
            float peak = 0f;
            for (int i = 0; i < frames; i++) {
                peak = Math.max(peak, Math.abs(left[i]));
                peak = Math.max(peak, Math.abs(right[i]));
            }
            float target = peak > 0.6f ? 1f - compAmount * 0.7f * (1f - 0.6f / peak) : 1f;
            target = Math.max(0.2f, Math.min(1.6f, target));
            float attack = 0.35f;
            float release = 0.02f;
            compEnv += (target - compEnv) * (target < compEnv ? attack : release);
            for (int i = 0; i < frames; i++) {
                left[i] *= compEnv;
                right[i] *= compEnv;
            }
        }

        // ---- mono reverb send, added back to both channels
        if (reverbMix > 0.005f) {
            for (int i = 0; i < frames; i++) {
                float send = (left[i] + right[i]) * 0.5f;
                float wet = 0f;
                for (int c = 0; c < 4; c++) {
                    float[] buf = combs[c];
                    int p = combPos[c];
                    float out = buf[p];
                    buf[p] = send + out * 0.72f;
                    combPos[c] = (p + 1) % combLen[c];
                    wet += out;
                }
                wet *= 0.25f;
                for (int c = 0; c < 2; c++) {
                    float[] buf = allpass[c];
                    int p = apPos[c];
                    float y = -wet + buf[p];
                    buf[p] = wet + y * 0.5f;
                    apPos[c] = (p + 1) % apLen[c];
                    wet = y;
                }
                left[i] += wet * reverbMix;
                right[i] += wet * reverbMix;
            }
        }

        // ---- ping-pong delay
        if (delayMix > 0.005f && delayBuf != null) {
            int len = delayBuf.length;
            for (int i = 0; i < frames; i++) {
                float dl = delayBuf[delayPos];
                float outL = left[i] + dl * delayMix;
                float outR = right[i] + dl * delayMix * 0.85f;
                delayBuf[delayPos] = (right[i] + left[i]) * 0.5f * delayFb + dl * 0.25f;
                delayPos = (delayPos + 1) % len;
                left[i] = outL;
                right[i] = outR;
            }
        }

        // ---- soft limit + back to 16 bit
        for (int i = 0; i < frames; i++) {
            float l = (float) Math.tanh(left[i]);
            float r = (float) Math.tanh(right[i]);
            pcm[i * channels] = (short) Math.max(-32768, Math.min(32767, l * 32767f));
            if (channels > 1) {
                pcm[i * channels + 1] = (short) Math.max(-32768, Math.min(32767, r * 32767f));
            }
        }
    }
}
