package dev.vexmount.perf;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Real measurements only: tick time bracketed by START/END tick events, per-section timers, counters. */
public final class MountPerformance {
    public static final class Section {
        public long count;
        public long totalNanos;
        public long maxNanos;
    }

    private static final Map<String, Section> SECTIONS = new TreeMap<>();
    private static final long[] ENDS = new long[101];
    private static int endsIdx;
    private static boolean endsFull;
    private static long tickStart, lastTick, maxTick, tickCount, tickTotal;

    public static long pathsComputed, pathFailures, stuckEvents, recoveries, gaveUp, autoDismounts, autoRemounts;

    private MountPerformance() {}

    public static void tickStart() { tickStart = System.nanoTime(); }

    public static void tickEnd() {
        long now = System.nanoTime();
        lastTick = now - tickStart;
        if (lastTick > maxTick) maxTick = lastTick;
        tickTotal += lastTick;
        tickCount++;
        ENDS[endsIdx] = now;
        endsIdx = (endsIdx + 1) % ENDS.length;
        if (endsIdx == 0) endsFull = true;
    }

    public static long begin() { return System.nanoTime(); }

    public static void end(String section, long startNanos) {
        long d = System.nanoTime() - startNanos;
        Section s = SECTIONS.computeIfAbsent(section, k -> new Section());
        s.count++;
        s.totalNanos += d;
        if (d > s.maxNanos) s.maxNanos = d;
    }

    public static double lastMspt() { return lastTick / 1_000_000.0; }
    public static double maxMspt() { return maxTick / 1_000_000.0; }
    public static double avgMspt() { return tickCount == 0 ? 0 : tickTotal / 1_000_000.0 / tickCount; }

    /** Measured from wall-clock spacing of the last 100 ticks; -1 until 100 ticks have been seen. */
    public static double tps() {
        if (!endsFull) return -1;
        long newest = ENDS[(endsIdx + ENDS.length - 1) % ENDS.length];
        long oldest = ENDS[endsIdx];
        long span = newest - oldest;
        if (span <= 0) return -1;
        return Math.min(20.0, 100.0 * 1_000_000_000.0 / span);
    }

    public static long usedMemoryMb() {
        Runtime r = Runtime.getRuntime();
        return (r.totalMemory() - r.freeMemory()) / (1024 * 1024);
    }

    public static Section section(String name) { return SECTIONS.get(name); }

    public static List<String> profileLines(boolean reset) {
        List<Map.Entry<String, Section>> rows = new ArrayList<>(SECTIONS.entrySet());
        rows.sort(Comparator.comparingLong((Map.Entry<String, Section> e) -> e.getValue().totalNanos).reversed());
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Section> e : rows) {
            Section s = e.getValue();
            if (s.count == 0) continue;
            out.add(String.format("%-14s calls %d, avg %.1f us, max %.1f us, total %.2f ms",
                    e.getKey(), s.count, s.totalNanos / 1000.0 / s.count, s.maxNanos / 1000.0, s.totalNanos / 1_000_000.0));
        }
        if (reset) SECTIONS.clear();
        return out;
    }
}
