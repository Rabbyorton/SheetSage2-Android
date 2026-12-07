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
    public static final String EXTRA_CANCEL = "cancel";   // v1.30: stop the running engine

    // v1.30 cancel support: the activity sends a cancel intent; the
    // service destroys the live engine process and the run thread
    // writes CANCELLED instead of DONE.
    static volatile Process activeProcess = null;
    static volatile boolean cancelRequested = false;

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
        if (intent != null && intent.getBooleanExtra(EXTRA_CANCEL, false)) {
            cancelRequested = true;
            Process p = activeProcess;
            if (p != null) {
                p.destroy();
                new Thread(new Runnable() {
                    @Override public void run() {
                        try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
                        Process p2 = activeProcess;
                        if (p2 != null) { try { p2.destroyForcibly(); } catch (Throwable ignored) {} }
                    }
                }).start();
            }
            return START_NOT_STICKY;
        }
        if (intent == null || running) return START_NOT_STICKY;
        cancelRequested = false;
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
                } catch (Throwable e) {
                    appendLog(outDir, "Engine launch error: " + e + "\n");
                }
                if (cancelRequested) {
                    try { new File(outDir, "INCOMPLETE").createNewFile(); } catch (Exception ignored) {}
                    appendLog(outDir, "[cancelled by user]\n");
                    writeStatus(outDir, "CANCELLED " + code);
                } else {
                    writeStatus(outDir, "DONE " + code);
                }
                activeProcess = null;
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
        activeProcess = proc;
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
        int rc = proc.waitFor();
        if (activeProcess == proc) activeProcess = null;
        return rc;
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
        b.setContentTitle("SheetSage2 — transcribing")
         .setContentText(songName + " · keep this notification = engine protected")
         .setSmallIcon(android.R.drawable.ic_media_play)
         .setContentIntent(pi)
         .setOngoing(true);
        return b.build();
    }
}
