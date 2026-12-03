package com.rabby.sheetsage2;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Minimal resumable-less file downloader with progress callbacks.
 *  Downloads to <name>.part first, renames on success so a half file
 *  is never mistaken for a complete model. */
public class Downloader {

    public interface Listener {
        void onProgress(String fileName, long done, long total);
        void onFileDone(String fileName);
        void onError(String message);
    }

    private volatile boolean cancelled = false;

    public void cancel() { cancelled = true; }

    /** Download one file. Returns true on success. */
    public boolean download(String urlStr, File dest, Listener listener) {
        String name = dest.getName();
        File part = new File(dest.getParentFile(), name + ".part");
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(30000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", "SheetSage2-Android/1.0");
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                listener.onError(name + ": HTTP " + code);
                return false;
            }
            long total = conn.getContentLengthLong();
            InputStream in = conn.getInputStream();
            FileOutputStream out = new FileOutputStream(part);
            byte[] buf = new byte[256 * 1024];
            long done = 0;
            long lastReport = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                if (cancelled) {
                    out.close();
                    in.close();
                    part.delete();
                    listener.onError("Download cancelled.");
                    return false;
                }
                out.write(buf, 0, n);
                done += n;
                if (done - lastReport > 512 * 1024) {
                    lastReport = done;
                    listener.onProgress(name, done, total);
                }
            }
            out.close();
            in.close();
            listener.onProgress(name, done, total);
            if (total > 0 && done != total) {
                part.delete();
                listener.onError(name + ": incomplete (" + done + " of " + total + " bytes)");
                return false;
            }
            if (dest.exists()) dest.delete();
            if (!part.renameTo(dest)) {
                listener.onError(name + ": could not move into place");
                return false;
            }
            listener.onFileDone(name);
            return true;
        } catch (Exception e) {
            listener.onError(name + ": " + e.getMessage());
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
