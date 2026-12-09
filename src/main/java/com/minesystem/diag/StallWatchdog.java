package com.minesystem.diag;

import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * Writes a thread dump when the client stops ticking, so a freeze can be diagnosed after the fact.
 *
 * <p>Added because one could not be. A save appeared to hang for nearly three minutes: the server
 * thread printed "Saving chunks for level ..." for every dimension and then nothing, and neither
 * "All chunks are saved" nor the client's own once-a-second lines appeared for 140 seconds. Partitioning
 * that window showed it was not our own code - the quest ledger on disk is under a kilobyte and is
 * written in the time it takes to say so, no server event of ours runs during a save, and every
 * blocking section we hold is short. But the logs could not say whose stall it was, because nothing
 * logs a stack.
 *
 * <p>So this watches the tick counter instead of guessing: when it stops advancing for longer than
 * {@link #STALL_MILLIS}, every thread's stack is written to a file under {@code logs/} and a warning
 * names the file. A thread dump is read from disk afterwards, which is what makes the next occurrence
 * answerable rather than arguable.
 *
 * <p>Deliberately silent in the normal case - it is a diagnostic, and a diagnostic that logs while
 * nothing is wrong is noise.
 */
@OnlyIn(Dist.CLIENT)
public final class StallWatchdog {

    private static final Logger LOGGER = LogUtils.getLogger();

    /**
     * How long the client may go without a tick before it counts as stalled.
     *
     * <p>Well past a garbage collection or a chunk save, both of which can legitimately take seconds on
     * a large pack - the point is to catch minutes, not to report every hesitation.
     */
    private static final long STALL_MILLIS = 20_000L;

    /** At most one dump this often, so one long freeze cannot fill the directory. */
    private static final long DUMP_COOLDOWN_MILLIS = 60_000L;

    /** The tick counter, written by the client thread and read by the watcher. */
    private static volatile long lastTickAt = System.currentTimeMillis();
    private static volatile long dumps;
    private static volatile long lastDumpAt;
    private static Thread watcher;

    private StallWatchdog() {
    }

    /** Called once, from client setup. Starts the daemon watcher; safe to call again. */
    public static synchronized void start() {
        if (watcher != null) return;
        lastTickAt = System.currentTimeMillis();
        watcher = new Thread(StallWatchdog::watch, "Aisys-StallWatchdog");
        // A daemon, so a stalled game can still be closed.
        watcher.setDaemon(true);
        watcher.start();
    }

    /**
     * Called from the client tick. Cheap: a volatile write, which is what makes it safe to call from
     * the hot path.
     */
    public static void tick() {
        lastTickAt = System.currentTimeMillis();
    }

    /** How long the client has been silent, in millis. Exposed for the tests and the status command. */
    public static long silentFor() {
        return System.currentTimeMillis() - lastTickAt;
    }

    /** How many dumps have been written this session. */
    public static long dumpCount() {
        return dumps;
    }

    private static void watch() {
        while (true) {
            try {
                Thread.sleep(1000L);
                long silent = silentFor();
                if (silent < STALL_MILLIS) continue;
                long now = System.currentTimeMillis();
                if (now - lastDumpAt < DUMP_COOLDOWN_MILLIS) continue;
                lastDumpAt = now;
                Path file = writeDump(silent);
                dumps++;
                if (file != null) {
                    LOGGER.warn("[minesystem] client stalled for {}s - thread dump written to {}",
                            silent / 1000, file);
                } else {
                    LOGGER.warn("[minesystem] client stalled for {}s (dump could not be written)",
                            silent / 1000);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (Throwable t) {
                // A diagnostic must never take the game down.
                LOGGER.warn("[minesystem] stall watchdog failed: {}", t.toString());
            }
        }
    }

    /**
     * Writes every thread's stack to a file.
     *
     * <p>{@code Thread.getAllStackTraces} rather than a {@link ThreadMXBean} walk: it is one call, it
     * does not need locks the stalled thread might hold, and the output is the same shape people read
     * from {@code jstack}.
     *
     * @return the file written, or null when it could not be
     */
    static Path writeDump(long silentMillis) {
        try {
            Path dir = Path.of("logs");
            Files.createDirectories(dir);
            String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            Path file = dir.resolve("minesystem-stall-" + stamp + ".txt");

            StringBuilder sb = new StringBuilder();
            sb.append("minesystem: client did not tick for ")
                    .append(silentMillis / 1000).append("s\n");
            sb.append("dump ").append(dumps + 1).append(" of this session\n");
            sb.append("heap: ").append(heapLine()).append('\n');
            sb.append("=== all threads ===\n\n");

            Map<Thread, StackTraceElement[]> traces = Thread.getAllStackTraces();
            for (Map.Entry<Thread, StackTraceElement[]> entry : traces.entrySet()) {
                Thread thread = entry.getKey();
                sb.append('"').append(thread.getName()).append('"')
                        .append(" id=").append(thread.getId())
                        .append(" state=").append(thread.getState())
                        .append(thread.isDaemon() ? " daemon" : "")
                        .append('\n');
                for (StackTraceElement frame : entry.getValue()) {
                    sb.append("    at ").append(frame).append('\n');
                }
                sb.append('\n');
            }

            // A per-thread ThreadInfo block follows, because it carries the lock each thread is blocked
            // on - which is the question a freeze actually raises.
            ThreadMXBean bean = ManagementFactory.getThreadMXBean();
            long[] ids = bean.getAllThreadIds();
            if (ids != null && ids.length > 0) {
                sb.append("=== lock owners and blocked-on ===\n\n");
                for (ThreadInfo info : bean.getThreadInfo(ids, true, true)) {
                    if (info == null) continue;
                    sb.append('"').append(info.getThreadName()).append('"')
                            .append(" state=").append(info.getThreadState()).append('\n');
                    if (info.getLockName() != null) {
                        sb.append("    waiting on ").append(info.getLockName())
                                .append(" owned by ").append(info.getLockOwnerName()).append('\n');
                    }
                    if (info.getLockedSynchronizers() != null && info.getLockedSynchronizers().length > 0) {
                        for (var lock : info.getLockedSynchronizers()) {
                            sb.append("    holds ").append(lock).append('\n');
                        }
                    }
                }
            }

            Files.writeString(file, sb.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            return file;
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] could not write stall dump: {}", t.toString());
            return null;
        }
    }

    private static String heapLine() {
        try {
            Runtime runtime = Runtime.getRuntime();
            long used = (runtime.totalMemory() - runtime.freeMemory()) / 1048576L;
            long max = runtime.maxMemory() / 1048576L;
            return used + "MB used of " + max + "MB";
        } catch (Throwable t) {
            return "unknown";
        }
    }
}