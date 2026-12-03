package com.rabby.sheetsage2;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Saves uncaught-exception stack traces to a file, so the crash log
 *  survives the crash itself. MainActivity shows it on the next launch
 *  and offers a Copy button — no more "the log died with the app". */
public class CrashLog {

    private static boolean installed = false;

    static File file(Context ctx) {
        return new File(ctx.getFilesDir(), "crash_log.txt");
    }

    public static synchronized void install(final Context ctx) {
        if (installed) return;
        installed = true;
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread t, Throwable e) {
                try {
                    StringWriter sw = new StringWriter();
                    e.printStackTrace(new PrintWriter(sw));
                    String text = "\n==== CRASH "
                            + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())
                            + " in thread " + t.getName() + " ====\n" + sw.toString();
                    FileOutputStream fos = new FileOutputStream(file(ctx), true);
                    fos.write(text.getBytes("UTF-8"));
                    fos.close();
                } catch (Exception ignored) {}
                if (prev != null) prev.uncaughtException(t, e);
            }
        });
    }

    /** Reads at most the last 32 KB — never load a whole log file into
     *  memory on the UI thread (a huge file froze the launch screen). */
    public static String read(Context ctx) {
        try {
            File f = file(ctx);
            if (!f.exists() || f.length() == 0) return null;
            RandomAccessFile raf = new RandomAccessFile(f, "r");
            long len = raf.length();
            int take = (int) Math.min(len, 32768);
            raf.seek(len - take);
            byte[] d = new byte[take];
            raf.readFully(d);
            raf.close();
            return new String(d, "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    public static void clear(Context ctx) {
        try { file(ctx).delete(); } catch (Exception ignored) {}
    }
}
