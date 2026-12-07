package com.rabby.sheetsage2;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;

/** Minimal RIFF/WAV reader/writer (16-bit PCM and float WAV as
 *  produced by Android decoders / the engine's own inputs).
 *  Pure Java. Used only for format support (decode-to-WAV). */
public class WavUtil {

    public static class Info {
        public int sampleRate, channels, bitsPerSample, audioFormat;
        public long dataOffset, dataLength;
        public double durationSec() {
            if (sampleRate <= 0 || channels <= 0 || bitsPerSample <= 0) return 0;
            long frames = dataLength / (channels * (bitsPerSample / 8));
            return (double) frames / sampleRate;
        }
        public int bytesPerFrame() { return Math.max(1, channels * (bitsPerSample / 8)); }
    }

    public static Info readInfo(File f) throws IOException {
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        try {
            if (raf.length() < 44) throw new IOException("not a WAV (too small)");
            byte[] hdr = new byte[12];
            raf.readFully(hdr);
            if (hdr[0] != 'R' || hdr[1] != 'I' || hdr[2] != 'F' || hdr[3] != 'F'
                    || hdr[8] != 'W' || hdr[9] != 'A' || hdr[10] != 'V' || hdr[11] != 'E')
                throw new IOException("not a WAV (no RIFF header)");
            Info info = new Info();
            long pos = 12;
            boolean haveFmt = false, haveData = false;
            while (pos + 8 <= raf.length()) {
                raf.seek(pos);
                byte[] ch = new byte[8];
                raf.readFully(ch);
                long size = u32le(ch, 4);
                String id = new String(ch, 0, 4, "US-ASCII");
                if ("fmt ".equals(id)) {
                    byte[] fmt = new byte[(int) Math.min(size, 40)];
                    raf.readFully(fmt);
                    info.audioFormat = u16le(fmt, 0);
                    info.channels = u16le(fmt, 2);
                    info.sampleRate = (int) u32le(fmt, 4);
                    info.bitsPerSample = fmt.length >= 16 ? u16le(fmt, 14) : 16;
                    haveFmt = true;
                } else if ("data".equals(id)) {
                    info.dataOffset = pos + 8;
                    info.dataLength = Math.min(size, raf.length() - info.dataOffset);
                    haveData = true;
                }
                pos += 8 + size + (size % 2);
                if (haveFmt && haveData) break;
            }
            if (!haveFmt || !haveData) throw new IOException("not a WAV (missing fmt/data)");
            return info;
        } finally { raf.close(); }
    }

    public static boolean isWav(File f) {
        try { readInfo(f); return true; } catch (Exception e) { return false; }
    }

    public static double durationSec(File f) {
        try { return readInfo(f).durationSec(); } catch (Exception e) { return 0; }
    }

    /** Write a complete WAV from raw PCM frames (used by the decoder). */
    public static void writeWav(File out, byte[] pcm, int sampleRate, int channels, int bits) throws IOException {
        Info info = new Info();
        info.sampleRate = sampleRate; info.channels = channels; info.bitsPerSample = bits; info.audioFormat = 1;
        FileOutputStream fos = new FileOutputStream(out);
        try {
            writeHeader(fos, info, pcm.length);
            fos.write(pcm);
        } finally { fos.close(); }
    }

    static void writeHeader(FileOutputStream fos, Info info, long dataLen) throws IOException {
        int byteRate = info.sampleRate * info.bytesPerFrame();
        int blockAlign = info.bytesPerFrame();
        fos.write(new byte[]{'R','I','F','F'});
        writeU32(fos, 36 + dataLen);
        fos.write(new byte[]{'W','A','V','E','f','m','t',' '});
        writeU32(fos, 16);
        writeU16(fos, info.audioFormat == 3 ? 3 : 1);
        writeU16(fos, info.channels);
        writeU32(fos, info.sampleRate);
        writeU32(fos, byteRate);
        writeU16(fos, blockAlign);
        writeU16(fos, info.bitsPerSample);
        fos.write(new byte[]{'d','a','t','a'});
        writeU32(fos, dataLen);
    }

    static int u16le(byte[] b, int off) { return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8); }
    static long u32le(byte[] b, int off) {
        return (b[off] & 0xffL) | ((b[off + 1] & 0xffL) << 8) | ((b[off + 2] & 0xffL) << 16) | ((b[off + 3] & 0xffL) << 24);
    }
    static void writeU16(FileOutputStream fos, int v) throws IOException {
        fos.write(v & 0xff); fos.write((v >> 8) & 0xff);
    }
    static void writeU32(FileOutputStream fos, long v) throws IOException {
        fos.write((int) (v & 0xff)); fos.write((int) ((v >> 8) & 0xff));
        fos.write((int) ((v >> 16) & 0xff)); fos.write((int) ((v >> 24) & 0xff));
    }
}
