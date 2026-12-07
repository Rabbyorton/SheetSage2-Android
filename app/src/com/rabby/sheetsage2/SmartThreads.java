package com.rabby.sheetsage2;

import java.io.File;
import java.io.FileInputStream;

/**
 * Smart Auto thread count (v1.35).
 *
 * "Auto (all)" used to pass threads=0, which made the engine use
 * every core — including the slow efficiency cores. Measured on a
 * Snapdragon 8s Gen 3 phone, all-cores was SLOWER than 4 threads
 * (9:53 vs 8:38 on the same clip): the efficiency cores become the
 * bottleneck every other core waits on, and the extra heat throttles
 * the fast cores.
 *
 * Smart Auto instead reads the per-core capacity map the kernel
 * publishes at /sys/devices/system/cpu/cpuN/cpu_capacity (a relative
 * performance number per core, max ~1024) and counts only the
 * performance cluster: cores at >= 70% of the best core's capacity.
 * On the 8s Gen 3 (1 prime + 4 performance + 3 efficiency) that
 * yields 5. The result is clamped to [2, coreCount].
 *
 * Any failure (files missing, unparsable, no spread between cores)
 * returns 0, which is the engine's "all cores" default — the old
 * behaviour — so a weird device can never be made worse or crash.
 * The pure decision lives in fromCapacities() so it can be
 * JVM-tested without a phone.
 */
public class SmartThreads {

    /** Pure decision: capacities -> thread count, or 0 for "all". */
    public static int fromCapacities(int[] caps) {
        if (caps == null || caps.length == 0) return 0;
        int max = 0;
        for (int c : caps) if (c > max) max = c;
        if (max <= 0) return 0;
        // No spread (uniform cores, or a kernel that reports the same
        // capacity everywhere): no slow cluster to avoid — use all.
        int min = Integer.MAX_VALUE;
        for (int c : caps) if (c < min) min = c;
        if (min >= (int) (0.7 * max)) return 0;
        int threshold = (int) Math.ceil(0.7 * max);
        int count = 0;
        for (int c : caps) if (c >= threshold) count++;
        if (count < 2) count = 2;
        if (count > caps.length) count = caps.length;
        return count;
    }

    /** Read the live capacity map and decide. 0 = fall back to all. */
    public static int compute() {
        try {
            int cores = Runtime.getRuntime().availableProcessors();
            if (cores <= 1) return 0;
            int[] caps = new int[cores];
            int read = 0;
            for (int i = 0; i < cores; i++) {
                File f = new File("/sys/devices/system/cpu/cpu" + i + "/cpu_capacity");
                if (!f.exists()) break;
                FileInputStream in = new FileInputStream(f);
                byte[] buf = new byte[16];
                int n = in.read(buf);
                in.close();
                if (n <= 0) break;
                caps[read++] = Integer.parseInt(new String(buf, 0, n, "UTF-8").trim());
            }
            if (read != cores) return 0; // partial map: don't guess
            return fromCapacities(caps);
        } catch (Exception e) {
            return 0;
        }
    }
}
