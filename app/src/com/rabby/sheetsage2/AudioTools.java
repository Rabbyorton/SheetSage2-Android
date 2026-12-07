package com.rabby.sheetsage2;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.ByteBuffer;

/** Any-audio support (v1.30): decode MP3/M4A/AAC/FLAC/OGG/Opus to a
 *  WAV the engine accepts, using Android's own MediaExtractor +
 *  MediaCodec — no bundled ffmpeg, no new native code. WAV input is
 *  passed through (copied); MP3 is also passed through untouched,
 *  because the engine already reads MP3. The full file is decoded. */
public class AudioTools {

    public static double durationSec(File f) {
        if (WavUtil.isWav(f)) return WavUtil.durationSec(f);
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(f.getAbsolutePath());
            String d = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (d != null) return Long.parseLong(d) / 1000.0;
        } catch (Exception ignored) {
        } finally {
            try { mmr.release(); } catch (Exception ignored) {}
        }
        return 0;
    }

    public static boolean isMp3(File f) {
        String n = f.getName().toLowerCase(java.util.Locale.US);
        return n.endsWith(".mp3");
    }

    /** Decode any supported audio file to 16-bit PCM WAV.
     *  Returns false with a plain reason in err[0] on failure. */
    public static boolean decodeToWav(File in, File out, String[] err) {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            if (WavUtil.isWav(in)) {
                copyFile(in, out);
                return true;
            }
            ex.setDataSource(in.getAbsolutePath());
            int track = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) { track = i; fmt = f; break; }
            }
            if (track < 0 || fmt == null) { err[0] = "No audio track found in that file."; return false; }
            String mime = fmt.getString(MediaFormat.KEY_MIME);
            if ("audio/raw".equals(mime) || "audio/x-wav".equals(mime)) { copyFile(in, out); return true; }
            ex.selectTrack(track);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(fmt, null, null, 0);
            codec.start();
            int sampleRate = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int channels = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            ByteArrayOutputStream pcm = new ByteArrayOutputStream();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean sawInputEos = false, sawOutputEos = false;
            long timeout = 60000;
            while (!sawOutputEos) {
                if (!sawInputEos) {
                    int inIdx = codec.dequeueInputBuffer(timeout);
                    if (inIdx >= 0) {
                        ByteBuffer buf = codec.getInputBuffer(inIdx);
                        int size = ex.readSampleData(buf, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            sawInputEos = true;
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int outIdx = codec.dequeueOutputBuffer(info, timeout);
                if (outIdx >= 0) {
                    ByteBuffer buf = codec.getOutputBuffer(outIdx);
                    if (info.size > 0) {
                        byte[] chunk = new byte[info.size];
                        buf.position(info.offset); buf.limit(info.offset + info.size);
                        buf.get(chunk);
                        pcm.write(chunk, 0, chunk.length);
                    }
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) sawOutputEos = true;
                    codec.releaseOutputBuffer(outIdx, false);
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                }
            }
            if (pcm.size() == 0) { err[0] = "That file decoded to silence — it may be corrupt or unsupported."; return false; }
            WavUtil.writeWav(out, pcm.toByteArray(), sampleRate, channels, 16);
            return true;
        } catch (Exception e) {
            err[0] = "Could not read that audio file (" + e.getMessage() + "). Supported: MP3, WAV, M4A/AAC, FLAC, OGG.";
            return false;
        } finally {
            try { if (codec != null) { codec.stop(); codec.release(); } } catch (Exception ignored) {}
            try { ex.release(); } catch (Exception ignored) {}
        }
    }

    static void copyFile(File in, File out) throws Exception {
        FileInputStream fis = new FileInputStream(in);
        java.io.FileOutputStream fos = new java.io.FileOutputStream(out);
        try {
            byte[] buf = new byte[256 * 1024];
            int n;
            while ((n = fis.read(buf)) != -1) fos.write(buf, 0, n);
        } finally { fis.close(); fos.close(); }
    }
}
