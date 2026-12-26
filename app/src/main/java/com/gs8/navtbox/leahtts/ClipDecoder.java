package com.gs8.navtbox.leahtts;

import android.media.MediaCodec;
import android.media.MediaDataSource;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Декодирует один Ogg Vorbis (кусок файла голоса) в PCM 16 бит моно штатным кодеком Android. */
final class ClipDecoder {

    static final class Pcm {
        final byte[] data;       // 16 бит, little endian, моно
        final int sampleRate;

        Pcm(byte[] data, int sampleRate) { this.data = data; this.sampleRate = sampleRate; }
    }

    private ClipDecoder() {}

    static Pcm decode(final byte[] file, final int offset, final int length) throws IOException {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            ex.setDataSource(new MediaDataSource() {
                @Override public int readAt(long position, byte[] buffer, int off, int size) {
                    if (position >= length) return -1;
                    int n = (int) Math.min(size, length - position);
                    System.arraycopy(file, offset + (int) position, buffer, off, n);
                    return n;
                }
                @Override public long getSize() { return length; }
                @Override public void close() {}
            });
            if (ex.getTrackCount() < 1) throw new IOException("no audio track");
            MediaFormat fmt = ex.getTrackFormat(0);
            String mime = fmt.getString(MediaFormat.KEY_MIME);
            ex.selectTrack(0);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(fmt, null, null, 0);
            codec.start();

            ByteArrayOutputStream pcm = new ByteArrayOutputStream(length * 8);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int rate = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 16000;
            int channels = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 1;
            boolean inDone = false, outDone = false;
            int guard = 0;
            while (!outDone && guard++ < 20000) {
                if (!inDone) {
                    int ii = codec.dequeueInputBuffer(10000);
                    if (ii >= 0) {
                        ByteBuffer ib = codec.getInputBuffer(ii);
                        int n = ex.readSampleData(ib, 0);
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int oi = codec.dequeueOutputBuffer(info, 10000);
                if (oi >= 0) {
                    ByteBuffer ob = codec.getOutputBuffer(oi);
                    if (info.size > 0) {
                        byte[] chunk = new byte[info.size];
                        ob.position(info.offset);
                        ob.get(chunk);
                        pcm.write(chunk);
                    }
                    codec.releaseOutputBuffer(oi, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true;
                } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                }
            }
            byte[] raw = pcm.toByteArray();
            if (channels > 1) raw = downmix(raw, channels);
            return new Pcm(raw, rate);
        } finally {
            if (codec != null) { try { codec.stop(); } catch (Exception ignored) {} codec.release(); }
            ex.release();
        }
    }

    private static byte[] downmix(byte[] raw, int ch) {
        int frames = raw.length / (2 * ch);
        byte[] out = new byte[frames * 2];
        for (int f = 0; f < frames; f++) {
            int sum = 0;
            for (int c = 0; c < ch; c++) {
                int i = (f * ch + c) * 2;
                sum += (short) ((raw[i] & 0xff) | (raw[i + 1] << 8));
            }
            short s = (short) (sum / ch);
            out[f * 2] = (byte) s;
            out[f * 2 + 1] = (byte) (s >> 8);
        }
        return out;
    }
}
