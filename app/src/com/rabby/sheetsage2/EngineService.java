package com.rabby.sheetsage2;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** Runs the yue-transcribe engine in a foreground service so a long
 *  transcription is not killed with the UI (v1.0 ran it from the
 *  activity and the app died ~7 minutes into a song).
 *  Contract with MainActivity, all inside the job's output folder:
 *    run_status.txt — "RUNNING <startMillis>" then "DONE <exitCode>"
 *    engine.log     — the engine's own stdout+stderr, appended live
 *    score.abc      — the engine's output on success
 *  The activity polls those files; if the UI is recreated mid-run it
 *  simply reattaches. */
public class EngineService extends Service {

    public static final String EXTRA_AUDIO = "audio";
    public static final String EXTRA_OUTDIR = "outdir";
    public static final String EXTRA_MODEL = "model";
    public static final String EXTRA_MODEL_CPU = "model_cpu";
    public static final String EXTRA_ENGINE = "engine";
    public static final String EXTRA_LIBDIR = "libdir";
    public static final String EXTRA_MELODY_ONLY = "melodyOnly";
    public static final String EXTRA_SONG_NAME = "songName";
    public static final String EXTRA_DEVICE = "device";   // "CPU" or "Vulkan0"
    public static final String EXTRA_THREADS = "threads"; // 0 = engine default (all cores)
    public static final String EXTRA_KIND = "kind";       // "sage" (default) or "mu" (MuScriptor)

    private static final String CHANNEL = "engine";
    private PowerManager.WakeLock wakeLock;
    private volatile boolean running = false;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        CrashLog.install(this);
    }

    static File statusFile(File outDir) { return new File(outDir, "run_status.txt"); }
    static File logFile(File outDir) { return new File(outDir, "engine.log"); }

    static void writeStatus(File outDir, String text) {
        try {
            FileWriter w = new FileWriter(statusFile(outDir), false);
            w.write(text);
            w.close();
        } catch (Exception ignored) {}
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || running) return START_NOT_STICKY;
        final String audio = intent.getStringExtra(EXTRA_AUDIO);
        final String outDirPath = intent.getStringExtra(EXTRA_OUTDIR);
        final String model = intent.getStringExtra(EXTRA_MODEL);
        final String modelCpu = intent.getStringExtra(EXTRA_MODEL_CPU);
        final String engine = intent.getStringExtra(EXTRA_ENGINE);
        final String libDir = intent.getStringExtra(EXTRA_LIBDIR);
        final boolean melodyOnly = intent.getBooleanExtra(EXTRA_MELODY_ONLY, false);
        final String songName = intent.getStringExtra(EXTRA_SONG_NAME);
        final String device = intent.getStringExtra(EXTRA_DEVICE);
        final int threads = intent.getIntExtra(EXTRA_THREADS, 0);
        final String kind = intent.getStringExtra(EXTRA_KIND);
        if (audio == null || outDirPath == null || model == null || engine == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        final File outDir = new File(outDirPath);
        outDir.mkdirs();

        startForeground(1, buildNotification(songName == null ? "song" : songName));

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SheetSage2:engine");
        wakeLock.acquire(60 * 60 * 1000L); // 1 h cap; a song takes minutes

        running = true;
        final long startMs = System.currentTimeMillis();
        writeStatus(outDir, "RUNNING " + startMs);
        // Heartbeat: keeps run_status.txt fresh so the UI can tell a
        // live run from a dead process (stale RUNNING) after a crash.
        new Thread(new Runnable() {
            @Override public void run() {
                while (running) {
                    try { Thread.sleep(15000); } catch (InterruptedException e) { return; }
                    if (running) writeStatus(outDir, "RUNNING " + startMs);
                }
            }
        }).start();
        new Thread(new Runnable() {
            @Override public void run() {
                int code = -1;
                String dev = (device == null || device.isEmpty()) ? "CPU" : device;
                try {
                    // Fresh log per run (user request, v1.23): the log
                    // used to accumulate every attempt since the song
                    // folder was created, so hours-old "GPU run failed"
                    // lines kept showing under new runs. The CPU
                    // fallback below still appends to THIS run's log —
                    // only the start of a run clears it.
                    try { logFile(outDir).delete(); } catch (Throwable ignored) {}
                    if ("mu".equals(kind)) {
                        // MuScriptor (SheetStudio v2.0): separate engine,
                        // separate flow — the SheetSage2 path below is
                        // untouched.
                        code = runMu(outDir, engine, model, audio, libDir, threads);
                    } else {
                    code = runOnce(outDir, engine, model, audio, melodyOnly, libDir, dev, threads);
                    // GPU safety net: if a Vulkan run produced nothing,
                    // retry once on CPU instead of failing the song —
                    // with the Q8 model when available (lighter on CPU
                    // than the F32 pair the GPU attempt used).
                    File abc = new File(outDir, "score.abc");
                    if (!"CPU".equals(dev) && (code != 0 || !abc.exists() || abc.length() == 0)) {
                        boolean q8Available = modelCpu != null
                                && new File(modelCpu).length() > 100_000_000L;
                        if (q8Available) {
                            appendLog(outDir, "GPU run failed (exit " + code + ") — retrying on CPU with "
                                    + new File(modelCpu).getName() + "…\n");
                            code = runOnce(outDir, engine, modelCpu, audio, melodyOnly, libDir, "CPU", threads);
                        } else {
                            // No Q8 safety net: an F32-on-CPU retry takes
                            // ~2x the Q8 time (measured: 978 s encode) —
                            // fail fast and say why instead of crawling.
                            appendLog(outDir, "GPU run failed (exit " + code + ") and the Q8 model pair is not "
                                    + "downloaded, so there is no fast CPU fallback. Download Q8 (1.01 GB) "
                                    + "from the MODEL card, or run this song on CPU with F32 (slow).\n");
                        }
                    }
                    }
                } catch (Throwable e) {
                    appendLog(outDir, "Engine launch error: " + e + "\n");
                }
                writeStatus(outDir, "DONE " + code);
                running = false;
                if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
                stopForeground(true);
                stopSelf();
            }
        }).start();
        return START_NOT_STICKY;
    }

    private static void appendLog(File outDir, String text) {
        try {
            FileOutputStream fos = new FileOutputStream(logFile(outDir), true);
            fos.write(text.getBytes("UTF-8"));
            fos.close();
        } catch (Exception ignored) {}
    }

    /** One engine run; returns the process exit code. Engine output is
     *  copied to engine.log by hand (ProcessBuilder.Redirect.appendTo
     *  is a Java 9 API and not safe on Android), capped at ~4 MB. */
    private int runOnce(File outDir, String engine, String model, String audio,
                        boolean melodyOnly, String libDir, String dev, int threads) throws Exception {
        File log = logFile(outDir);
        List<String> cmd = new ArrayList<String>();
        cmd.add(engine);
        cmd.add("--model"); cmd.add(model);
        cmd.add("--audio"); cmd.add(audio);
        cmd.add("--out"); cmd.add(new File(outDir, "score.abc").getAbsolutePath());
        cmd.add("--device"); cmd.add(dev);
        if (melodyOnly) cmd.add("--melody-only");
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(outDir);
        pb.redirectErrorStream(true);
        pb.environment().put("LD_LIBRARY_PATH", libDir == null ? "" : libDir);
        if (threads > 0) {
            // Picked up by the patched backend (YUE_THREADS) and OpenMP.
            pb.environment().put("YUE_THREADS", "" + threads);
            pb.environment().put("OMP_NUM_THREADS", "" + threads);
        }
        String vkSafe = "";
        if ("Vulkan0".equals(dev)) {
            // Adreno driver fails to compile ggml's fp16-accumulation /
            // cooperative-matrix matmul pipelines (createComputePipeline:
            // ErrorUnknown on matmul_quant_f32_f16acc, seen 29 Nov 2026).
            // Force the plain f32-accumulation pipelines instead.
            pb.environment().put("GGML_VK_DISABLE_F16", "1");
            pb.environment().put("GGML_VK_DISABLE_COOPMAT", "1");
            pb.environment().put("GGML_VK_DISABLE_COOPMAT2", "1");
            // v1.2.1 still failed on matmul_quant_f32_aligned_1 — the Q8
            // matmul may route through integer-dot-product shaders; off too.
            pb.environment().put("GGML_VK_DISABLE_INTEGER_DOT_PRODUCT", "1");
            // F32 runs (29 Nov 2026) got past shader compile and weight
            // load, then died with vk::DeviceLostError on submit — at
            // chunks 100, 256 and 32 with sync submission. v1.21 goes
            // to the configuration ggml's own issue tracker validated
            // for watchdog DeviceLost on integrated GPUs: ONE node per
            // submission, so no single submit can run long enough to
            // trip the GPU watchdog, plus a smaller attention chunk
            // (64 queries per block instead of 256) so each attention
            // kernel is short as well.
            pb.environment().put("GGML_VK_MAX_NODES_PER_SUBMIT", "1");
            pb.environment().put("GGML_VK_DISABLE_ASYNC", "1");
            // Patched engine: chunked standard attention in the MERT
            // encoder instead of one seconds-long flash-attention
            // dispatch over all 7,500 frames (Adreno watchdog kill).
            pb.environment().put("YUE_ATTN_CHUNK", "64");
            // The F32 MERT weights load as ONE 2,412 MB backend buffer —
            // past the 2 GiB mark where 32-bit shader offsets overflow.
            // Cap every Vulkan allocation/buffer at 256 MiB so ggml
            // splits the weights across several buffers instead.
            pb.environment().put("GGML_VK_FORCE_MAX_ALLOCATION_SIZE", "268435456");
            pb.environment().put("GGML_VK_FORCE_MAX_BUFFER_SIZE", "268435456");
            vkSafe = " vk-safe(f32acc,no-coopmat,no-idot,submit<=1,no-async,chunked-attn64,alloc<=256M)";
        } else if ("GPUOpenCL".equals(dev)) {
            // Restored to the v1.18 configuration at the user's
            // direction (29 Nov 2026): the absolute vendor path is
            // refused by the linker namespace within seconds, and the
            // run falls back to CPU and completes — "fast and good".
            // The v1.19 vendor-copy route was WORSE: the copy loaded
            // and OpenCL init then hung for the watchdog's full 180s
            // before the kill. OpenCL stays parked until Qualcomm's
            // driver can init from an app process on this HyperOS.
            pb.environment().put("OCL_ICD_FILENAMES", "/vendor/lib64/libOpenCL.so");
            // Same long-kernel insurance as Vulkan: chunked attention
            // in the MERT encoder instead of one flash-attention pass.
            pb.environment().put("YUE_ATTN_CHUNK", "256");
            vkSafe = " opencl(icd=vendor+native-lib,chunked-attn)";
        }
        appendLog(outDir, "[run] device=" + dev + " threads=" + (threads > 0 ? "" + threads : "all")
                + " model=" + new File(model).getName() + vkSafe + "\n");
        Process proc = pb.start();
        // Startup watchdog: a healthy engine prints its first lines
        // within seconds. The OpenCL soname attempt hung inside the
        // loader for 26+ minutes with ZERO output — never let a
        // silent start eat the user's time again. Only the startup
        // phase is guarded: a running encode legitimately prints
        // nothing for minutes.
        final Process fproc = proc;
        final boolean[] anyOut = { false };
        final boolean[] wdKilled = { false };
        Thread wd = new Thread(new Runnable() {
            @Override public void run() {
                try { Thread.sleep(180000); } catch (InterruptedException e) { return; }
                if (!anyOut[0]) {
                    appendLog(outDir, "[watchdog] no engine output for 180s after start — killing this run\n");
                    wdKilled[0] = true;
                    fproc.destroy();
                    // Escalate: a run stuck in a userspace spin ignores
                    // SIGTERM only if it handles it — force it. (A run
                    // stuck inside a kernel driver call cannot be
                    // killed at all; only force-stopping the app
                    // clears that, as the OpenCL hang showed.)
                    try { Thread.sleep(5000); } catch (InterruptedException e) { return; }
                    if (!anyOut[0]) {
                        try { fproc.destroyForcibly(); } catch (Throwable ignored) {}
                    }
                }
            }
        });
        wd.setDaemon(true);
        wd.start();
        InputStream in = proc.getInputStream();
        FileOutputStream fos = new FileOutputStream(log, true);
        byte[] buf = new byte[4096];
        int n;
        long written = log.length();
        boolean capped = false;
        try {
            while ((n = in.read(buf)) != -1) {
                anyOut[0] = true;
                if (written < 4_000_000L) {
                    fos.write(buf, 0, n);
                    fos.flush();
                    written += n;
                } else if (!capped) {
                    capped = true;
                    fos.write("\n[log capped at 4 MB — engine output continues unstored]\n".getBytes("UTF-8"));
                    fos.flush();
                }
            }
        } catch (java.io.IOException ioe) {
            // The watchdog's destroy() interrupts this read. In
            // v1.19–v1.21 that exception escaped runOnce and aborted
            // the whole transcription WITHOUT the CPU fallback — the
            // regression the user flagged ("1.18 was fast and good").
            // A watchdog kill must look like an ordinary failed run:
            // swallow it and let waitFor() hand back a failure code.
            if (!wdKilled[0]) throw ioe;
        }
        fos.close();
        wd.interrupt();
        return proc.waitFor();
    }

    // ------------------------------------------------------------ MuScriptor

    /** MuScriptor run: decode the song to 16 kHz mono WAV (the engine's
     *  required input), then run the muscriptor CLI, which writes a
     *  multi-track transcription.mid + transcription.mid.summary.
     *  Returns the engine exit code; -1 on a decode failure. */
    private int runMu(File outDir, String engine, String model, String audio,
                      String libDir, int threads) throws Exception {
        File wav = new File(outDir, "input16k.wav");
        appendLog(outDir, "[decode] preparing 16 kHz mono audio for MuScriptor…\n");
        long secs;
        try {
            secs = decodeTo16kWav(new File(audio), wav, outDir);
        } catch (Exception e) {
            appendLog(outDir, "[decode] FAILED: " + e + "\n");
            return -1;
        }
        appendLog(outDir, "[decode] ready: " + secs + " s of audio\n");
        File mid = new File(outDir, "transcription.mid");
        mid.delete();
        new File(outDir, "transcription.mid.summary").delete();
        List<String> cmd = new ArrayList<String>();
        cmd.add(engine);
        cmd.add(model);
        cmd.add(wav.getAbsolutePath());
        cmd.add(mid.getAbsolutePath());
        if (threads > 0) { cmd.add("--threads"); cmd.add("" + threads); }
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(outDir);
        pb.redirectErrorStream(true);
        pb.environment().put("LD_LIBRARY_PATH", libDir == null ? "" : libDir);
        appendLog(outDir, "[run] engine=muscriptor device=CPU threads="
                + (threads > 0 ? "" + threads : "all") + " model=" + new File(model).getName() + "\n");
        Process proc = pb.start();
        // Same startup watchdog + kill handling as the SheetSage2 path:
        // a watchdog kill must surface as an ordinary failed run.
        final Process fproc = proc;
        final boolean[] anyOut = { false };
        final boolean[] wdKilled = { false };
        Thread wd = new Thread(new Runnable() {
            @Override public void run() {
                try { Thread.sleep(180000); } catch (InterruptedException e) { return; }
                if (!anyOut[0]) {
                    appendLog(outDir, "[watchdog] no engine output for 180s after start — killing this run\n");
                    wdKilled[0] = true;
                    fproc.destroy();
                    try { Thread.sleep(5000); } catch (InterruptedException e) { return; }
                    if (!anyOut[0]) {
                        try { fproc.destroyForcibly(); } catch (Throwable ignored) {}
                    }
                }
            }
        });
        wd.setDaemon(true);
        wd.start();
        File log = logFile(outDir);
        InputStream in = proc.getInputStream();
        FileOutputStream fos = new FileOutputStream(log, true);
        byte[] buf = new byte[4096];
        int n;
        long written = log.length();
        boolean capped = false;
        try {
            while ((n = in.read(buf)) != -1) {
                anyOut[0] = true;
                if (written < 4_000_000L) {
                    fos.write(buf, 0, n);
                    fos.flush();
                    written += n;
                } else if (!capped) {
                    capped = true;
                    fos.write("\n[log capped at 4 MB — engine output continues unstored]\n".getBytes("UTF-8"));
                    fos.flush();
                }
            }
        } catch (java.io.IOException ioe) {
            if (!wdKilled[0]) throw ioe;
        }
        fos.close();
        wd.interrupt();
        return proc.waitFor();
    }

    /** Decode any song file (MP3/WAV/…) to a 16 kHz mono PCM16 WAV.
     *  Pass 1 decodes with MediaCodec to a mono temp file at the
     *  native rate; pass 2 resamples (linear interpolation, with a
     *  3-tap smoothing filter when downsampling) into the WAV.
     *  Returns the audio length in seconds. */
    private long decodeTo16kWav(File src, File dst, File outDir) throws Exception {
        android.media.MediaExtractor ex = new android.media.MediaExtractor();
        ex.setDataSource(src.getAbsolutePath());
        int track = -1;
        android.media.MediaFormat fmt = null;
        for (int i = 0; i < ex.getTrackCount(); i++) {
            android.media.MediaFormat f = ex.getTrackFormat(i);
            String mime = f.getString(android.media.MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) { track = i; fmt = f; break; }
        }
        if (track < 0) { ex.release(); throw new Exception("no audio track in the file"); }
        ex.selectTrack(track);
        String mime = fmt.getString(android.media.MediaFormat.KEY_MIME);
        int inRate = fmt.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE);
        int inCh = fmt.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT);
        appendLog(outDir, "[decode] source: " + mime + ", " + inRate + " Hz, " + inCh + " ch\n");
        android.media.MediaCodec dec = android.media.MediaCodec.createDecoderByType(mime);
        dec.configure(fmt, null, null, 0);
        dec.start();
        File tmp = new File(outDir, "decode_mono.tmp");
        java.io.BufferedOutputStream tos = new java.io.BufferedOutputStream(new FileOutputStream(tmp));
        long totalFrames = 0;
        try {
            android.media.MediaCodec.BufferInfo info = new android.media.MediaCodec.BufferInfo();
            boolean inEos = false, outEos = false;
            byte[] carry = new byte[0];
            while (!outEos) {
                if (!inEos) {
                    int inIdx = dec.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        java.nio.ByteBuffer ib = dec.getInputBuffer(inIdx);
                        int sz = ex.readSampleData(ib, 0);
                        if (sz < 0) {
                            dec.queueInputBuffer(inIdx, 0, 0, 0,
                                    android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inEos = true;
                        } else {
                            dec.queueInputBuffer(inIdx, 0, sz, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int outIdx = dec.dequeueOutputBuffer(info, 10000);
                if (outIdx >= 0) {
                    java.nio.ByteBuffer ob = dec.getOutputBuffer(outIdx);
                    int frameBytes = 2 * inCh;
                    int avail = info.size + carry.length;
                    byte[] chunk = new byte[avail];
                    System.arraycopy(carry, 0, chunk, 0, carry.length);
                    ob.position(info.offset);
                    ob.get(chunk, carry.length, info.size);
                    int frames = avail / frameBytes;
                    int used = frames * frameBytes;
                    byte[] mono = new byte[frames * 2];
                    for (int fr = 0; fr < frames; fr++) {
                        int acc = 0;
                        for (int c = 0; c < inCh; c++) {
                            int o = fr * frameBytes + c * 2;
                            acc += (short) ((chunk[o] & 0xFF) | (chunk[o + 1] << 8));
                        }
                        short v = (short) (acc / inCh);
                        mono[fr * 2] = (byte) (v & 0xFF);
                        mono[fr * 2 + 1] = (byte) ((v >> 8) & 0xFF);
                    }
                    tos.write(mono);
                    totalFrames += frames;
                    carry = new byte[avail - used];
                    System.arraycopy(chunk, used, carry, 0, carry.length);
                    dec.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outEos = true;
                } else if (outIdx == android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    android.media.MediaFormat nf = dec.getOutputFormat();
                    inRate = nf.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE);
                    inCh = nf.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT);
                }
            }
        } finally {
            try { tos.close(); } catch (Exception ignored) {}
            try { dec.stop(); dec.release(); } catch (Exception ignored) {}
            ex.release();
        }
        // Pass 2: resample the mono temp file to 16 kHz into the WAV.
        final double step = inRate / 16000.0;
        final long totalIn = totalFrames;
        final long totalOut = (long) (totalIn / step);
        final java.io.RandomAccessFile rin = new java.io.RandomAccessFile(tmp, "r");
        final short[] win = new short[8192];
        final long[] winBase = { -1 };
        final int[] winLen = { 0 };
        class Win {
            short at(long i) throws Exception {
                if (i < 0) i = 0;
                if (i >= totalIn) i = totalIn - 1;
                if (winBase[0] < 0 || i < winBase[0] || i >= winBase[0] + winLen[0]) {
                    long base = Math.max(0, i - 64);
                    rin.seek(base * 2);
                    int want = (int) Math.min(win.length, totalIn - base);
                    byte[] rb = new byte[want * 2];
                    rin.readFully(rb);
                    for (int k = 0; k < want; k++) win[k] = (short) ((rb[k * 2] & 0xFF) | (rb[k * 2 + 1] << 8));
                    winBase[0] = base;
                    winLen[0] = want;
                }
                return win[(int) (i - winBase[0])];
            }
            short smooth(long i) throws Exception {
                if (step <= 1.5) return at(i);
                return (short) ((at(i - 1) + 2 * at(i) + at(i + 1)) / 4);
            }
        }
        Win w = new Win();
        java.io.RandomAccessFile rout = new java.io.RandomAccessFile(dst, "rw");
        rout.setLength(0);
        rout.write(new byte[44]); // header patched below
        byte[] obuf = new byte[8192 * 2];
        int opos = 0;
        for (long i = 0; i < totalOut; i++) {
            double pos = i * step;
            long i0 = (long) pos;
            double frac = pos - i0;
            int s0 = w.smooth(i0);
            int s1 = w.smooth(i0 + 1);
            short v = (short) (s0 + (int) ((s1 - s0) * frac));
            obuf[opos++] = (byte) (v & 0xFF);
            obuf[opos++] = (byte) ((v >> 8) & 0xFF);
            if (opos == obuf.length) { rout.write(obuf); opos = 0; }
        }
        if (opos > 0) rout.write(obuf, 0, opos);
        long dataBytes = totalOut * 2;
        rout.seek(0);
        rout.writeBytes("RIFF");
        writeU32le(rout, 36 + dataBytes);
        rout.writeBytes("WAVE");
        rout.writeBytes("fmt ");
        writeU32le(rout, 16);
        writeU16le(rout, 1);
        writeU16le(rout, 1);
        writeU32le(rout, 16000);
        writeU32le(rout, 32000);
        writeU16le(rout, 2);
        writeU16le(rout, 16);
        rout.writeBytes("data");
        writeU32le(rout, dataBytes);
        rout.close();
        rin.close();
        tmp.delete();
        return totalOut / 16000;
    }

    private static void writeU32le(java.io.RandomAccessFile f, long v) throws Exception {
        f.write((int) (v & 0xFF)); f.write((int) ((v >> 8) & 0xFF));
        f.write((int) ((v >> 16) & 0xFF)); f.write((int) ((v >> 24) & 0xFF));
    }

    private static void writeU16le(java.io.RandomAccessFile f, int v) throws Exception {
        f.write(v & 0xFF); f.write((v >> 8) & 0xFF);
    }

    private Notification buildNotification(String songName) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Transcription",
                    NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setContentTitle("SheetStudio — transcribing")
         .setContentText(songName + " · keep this notification = engine protected")
         .setSmallIcon(android.R.drawable.ic_media_play)
         .setContentIntent(pi)
         .setOngoing(true);
        return b.build();
    }
}
