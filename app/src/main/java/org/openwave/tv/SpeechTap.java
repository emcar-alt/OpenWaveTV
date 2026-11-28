package org.openwave.tv;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Pass-through audio processor that records loudness in 100 ms bins keyed by media time.
 * Used to line subtitles up with the speech actually heard.
 */
final class SpeechTap extends BaseAudioProcessor {
    static final int BIN_MS = 100;
    static final int MAX_BINS = 36000 * 3; // three hours
    final float[] energy = new float[MAX_BINS];
    final boolean[] have = new boolean[MAX_BINS];
    /** Media position of the next audio sample after a seek or start; set from the main thread. */
    volatile long discontinuityMs;
    private long baseBin;
    private long binsSinceFlush;
    private double sumSquares;
    private long frames;
    private int channels = 2, framesPerBin = 4800;
    private boolean fresh = true;
    private byte[] scratch = new byte[8192];

    @Override protected AudioProcessor.AudioFormat onConfigure(AudioProcessor.AudioFormat in) {
        if (in.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET;
        channels = Math.max(1, in.channelCount);
        framesPerBin = Math.max(1, in.sampleRate * BIN_MS / 1000);
        return in;
    }

    @Override protected void onFlush() { fresh = true; sumSquares = 0; frames = 0; binsSinceFlush = 0; }

    @Override public void queueInput(ByteBuffer input) {
        if (fresh) { baseBin = discontinuityMs / BIN_MS; binsSinceFlush = 0; fresh = false; }
        int size = input.remaining();
        ByteBuffer view = input.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int stride = 2 * channels;
        while (view.remaining() >= stride) {
            long acc = 0;
            for (int c = 0; c < channels; c++) { short s = view.getShort(); acc += (long) s * s; }
            sumSquares += acc / (double) channels;
            if (++frames >= framesPerBin) {
                long bin = baseBin + binsSinceFlush++;
                if (bin >= 0 && bin < MAX_BINS) { energy[(int) bin] = (float) (Math.sqrt(sumSquares / frames) / 32768.0); have[(int) bin] = true; }
                sumSquares = 0; frames = 0;
            }
        }
        // Copy through a scratch array: the pipeline may hand back our own output buffer as input.
        if (scratch.length < size) scratch = new byte[size];
        input.get(scratch, 0, size);
        ByteBuffer out = replaceOutputBuffer(size);
        out.put(scratch, 0, size);
        out.flip();
    }

    int collectedBins() { int n = 0; for (boolean b : have) if (b) n++; return n; }
}
