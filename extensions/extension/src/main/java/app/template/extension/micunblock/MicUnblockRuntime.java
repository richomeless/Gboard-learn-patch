package app.template.extension.micunblock;

import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import rikka.shizuku.Shizuku;

/**
 * Unblocks the microphone (Android's "Microphone access" privacy toggle) when Gboard's voice typing
 * starts and blocks it again when it ends, by running {@code cmd sensor_privacy enable|disable}
 * through Shizuku.
 *
 * Two kinds of voice typing are handled:
 * - Standard: hooks in the voice key handler (onVoiceKey) and the "dictating state changed"
 *   callback (onDictating).
 * - Rambler (agentic dictation): it skips those hooks, but logs when it is activated / deactivated,
 *   and Gboard can read its own log lines, so a logcat watcher reports them (see start()).
 *
 * Each mode has its own flag, and one small tick loop (running only while something is active or
 * the microphone is still unblocked) decides what the microphone should be. That way one mode
 * ending can never block the microphone in the middle of the other one, a missed event is
 * corrected by the next tick, and a failed command is retried. Never throws into Gboard.
 *
 * Diagnostic log: everything that happens (events, decisions, Shizuku results, Rambler's own log
 * lines) is kept in a small in-memory ring and written, a few seconds after the last change, to
 * /sdcard/Download/gboard-mic-log.txt through Shizuku, so it can be opened and pasted.
 */
public final class MicUnblockRuntime {
    private static final String TAG = "MicUnblock";
    private static final String AGENTIC_TAG = "AgenticDictationExtension";

    /** Key code of Gboard's voice typing key (LAUNCH_VOICE_IME) and of STOP_VOICE_IME. */
    private static final int KEY_LAUNCH_VOICE = -10042;
    private static final int KEY_STOP_VOICE = -10066;

    /** If dictation never starts after the key was tapped, block the microphone again after this. */
    private static final long LAUNCH_TIMEOUT_MS = 20_000L;
    /** Wait a little after dictation ends so a quick restart does not flip the toggle twice. */
    private static final long REBLOCK_DELAY_MS = 1_500L;
    /** Safety net: a Rambler session whose "deactivated" line was missed is dropped after this. */
    private static final long AGENTIC_MAX_MS = 10 * 60_000L;

    private static final long TICK_MS = 1_000L;
    private static final long TICK_SLOW_MS = 10_000L;
    /** Stop retrying failed commands after this many in a row (the next keyboard event retries). */
    private static final int MAX_FAILS = 30;

    private static final long WATCHER_CHECK_MS = 30_000L;
    private static final long WATCHER_REPLY_MS = 3_000L;

    private static final int PERMISSION_REQUEST_CODE = 4217;

    private static final int UNBLOCKED = 0;
    private static final int BLOCKED = 1;
    /** Nothing was changed by us (or the last unblock failed), so the microphone is left alone. */
    private static final int UNKNOWN = -1;

    private static final String LOG_FILE = "/sdcard/Download/gboard-mic-log.txt";
    private static final int LOG_MAX_LINES = 700;
    private static final int LOG_MAX_LINE_CHARS = 220;
    private static final long LOG_FLUSH_DELAY_MS = 3_000L;
    private static final long LOG_RETRY_DELAY_MS = 15_000L;
    private static final int LOG_MAX_RETRIES = 20;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    // One thread, so unblock / block commands always run in the order they were requested.
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    // Separate thread for the log file, so writing it never delays an unblock.
    private static final ExecutorService LOG_EXEC = Executors.newSingleThreadExecutor();

    private static final ArrayDeque<String> LOG_LINES = new ArrayDeque<>();
    private static final SimpleDateFormat LOG_TIME = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private static final AtomicBoolean flushScheduled = new AtomicBoolean(false);
    private static int flushRetries; // LOG_EXEC thread only

    // Standard voice typing.
    private static volatile boolean dictating;
    private static volatile boolean launchPending;
    private static volatile long launchDeadline;
    // Rambler (set from its log lines).
    private static volatile boolean adActive;
    private static volatile long adSince;

    /** What we last asked the microphone toggle to be. */
    private static volatile int target = UNKNOWN;
    private static volatile int failStreak;

    // Main thread only.
    private static long idleSince;
    private static long lastWatcherCheck;
    private static boolean startedOnce;

    // Log watcher.
    private static Thread watcherThread;
    private static volatile Process logProcess;
    private static volatile long hbSeq;
    private static volatile long hbSeen;

    private static boolean permissionAsked;
    private static boolean listenerAdded;

    private static final Runnable FLUSH = () -> {
        flushScheduled.set(false);
        LOG_EXEC.execute(MicUnblockRuntime::writeLog);
    };

    private static final Runnable TICK = () -> {
        try {
            evaluate();
        } catch (Throwable t) {
            Log.w(TAG, "tick failed", t);
        }
        scheduleNextTick();
    };

    private MicUnblockRuntime() {
    }

    /**
     * Called (cheaply, repeatedly) from onStartInputView. Starts the Rambler log watcher, checks
     * now and then that it still receives lines, and re-runs the decision loop.
     */
    public static void start() {
        try {
            if (!startedOnce) {
                startedOnce = true;
                rec("=== Gboard process started: pid=" + android.os.Process.myPid()
                        + ", sdk=" + android.os.Build.VERSION.SDK_INT + " ===");
            }
            startWatcher();
            checkWatcher();
            rec("keyboard shown: want=" + wanted(SystemClock.elapsedRealtime())
                    + ", mic=" + targetName() + ", rambler=" + adActive
                    + ", dictating=" + dictating
                    + ", watcherAlive=" + (watcherThread != null && watcherThread.isAlive()));
            kick();
        } catch (Throwable t) {
            Log.w(TAG, "start failed", t);
        }
    }

    /** Hook in the handler of Gboard's key events: keyCode is the code of the pressed key. */
    public static void onVoiceKey(int keyCode) {
        try {
            if (keyCode == KEY_LAUNCH_VOICE) {
                rec("event: voice key (launch)");
                launchDeadline = SystemClock.elapsedRealtime() + LAUNCH_TIMEOUT_MS;
                launchPending = true;
                kick();
            } else if (keyCode == KEY_STOP_VOICE) {
                rec("event: voice key (stop)");
                launchPending = false;
                kick();
            }
        } catch (Throwable t) {
            Log.w(TAG, "onVoiceKey failed", t);
        }
    }

    /** Hook in Gboard's "dictating state changed" callback. */
    public static void onDictating(boolean on) {
        try {
            rec("event: dictating=" + on);
            dictating = on;
            if (on) {
                launchPending = false;
            }
            kick();
        } catch (Throwable t) {
            Log.w(TAG, "onDictating failed", t);
        }
    }

    private static void onAgenticActivated() {
        rec("event: rambler activated");
        adSince = SystemClock.elapsedRealtime();
        adActive = true;
        launchPending = false;
        kick();
    }

    private static void onAgenticDeactivated() {
        // The extension also logs its deactivation lines when the keyboard just reappears, so
        // only react to the ones that follow an activation.
        if (!adActive) {
            rec("event: rambler deactivation line ignored (was not active)");
            return;
        }
        rec("event: rambler deactivated");
        adActive = false;
        kick();
    }

    private static String targetName() {
        int t = target;
        return t == UNBLOCKED ? "unblocked" : (t == BLOCKED ? "blocked-by-us" : "untouched");
    }

    // ---- decision loop (main thread) ----

    private static boolean wanted(long now) {
        return dictating
                || (adActive && now - adSince < AGENTIC_MAX_MS)
                || (launchPending && now < launchDeadline);
    }

    /** Runs the decision now and keeps it running while there is something to do. */
    private static void kick() {
        failStreak = 0;
        MAIN.removeCallbacks(TICK);
        MAIN.post(TICK);
    }

    private static void scheduleNextTick() {
        int fails = failStreak;
        if (fails > MAX_FAILS) {
            return;
        }
        if (wanted(SystemClock.elapsedRealtime()) || target == UNBLOCKED) {
            MAIN.removeCallbacks(TICK);
            MAIN.postDelayed(TICK, fails > 0 ? TICK_SLOW_MS : TICK_MS);
        }
    }

    private static void evaluate() {
        long now = SystemClock.elapsedRealtime();
        if (wanted(now)) {
            idleSince = 0L;
            if (target != UNBLOCKED) {
                rec("decision: unblock (mic=" + targetName() + ")");
                enqueue(false);
            }
            return;
        }
        if (target != UNBLOCKED) {
            idleSince = 0L;
            return;
        }
        // Nobody needs the microphone any more: block it again after a short grace period.
        if (idleSince == 0L) {
            idleSince = now;
        } else if (now - idleSince >= REBLOCK_DELAY_MS) {
            idleSince = 0L;
            rec("decision: block again (nobody needs the mic)");
            enqueue(true);
        }
    }

    private static void enqueue(final boolean block) {
        target = block ? BLOCKED : UNBLOCKED;
        EXEC.execute(() -> {
            boolean ok = false;
            try {
                ok = setBlocked(block);
            } catch (Throwable t) {
                rec((block ? "block" : "unblock") + " threw: " + t);
                Log.w(TAG, "command failed", t);
            }
            if (ok) {
                failStreak = 0;
            } else {
                failStreak++;
                // A failed block leaves the microphone unblocked, so the loop keeps trying.
                target = block ? UNBLOCKED : UNKNOWN;
                rec((block ? "block" : "unblock") + " FAILED (fails in a row: " + failStreak + ")");
            }
        });
    }

    private static java.lang.Process shizukuProcess(String[] cmd) throws Exception {
        // Shizuku.newProcess is private in the 13.x API, but still works through reflection.
        Method newProcess = Shizuku.class.getDeclaredMethod(
                "newProcess", String[].class, String[].class, String.class);
        newProcess.setAccessible(true);
        return (java.lang.Process) newProcess.invoke(null, cmd, null, null);
    }

    /** Returns true when the command ran. Asks Shizuku for permission the first time. */
    private static boolean setBlocked(boolean block) throws Exception {
        String what = block ? "block" : "unblock";
        if (!Shizuku.pingBinder() || Shizuku.isPreV11()) {
            rec(what + ": Shizuku is not running (no binder)");
            return false;
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            rec(what + ": Shizuku permission not granted" + (permissionAsked ? "" : ", asking now"));
            if (!permissionAsked) {
                permissionAsked = true;
                if (!listenerAdded) {
                    listenerAdded = true;
                    Shizuku.addRequestPermissionResultListener((code, result) -> {
                        if (code == PERMISSION_REQUEST_CODE
                                && result == PackageManager.PERMISSION_GRANTED) {
                            MAIN.post(MicUnblockRuntime::kick);
                        }
                    });
                }
                Shizuku.requestPermission(PERMISSION_REQUEST_CODE);
            }
            return false;
        }

        String[] cmd = {
                "cmd", "sensor_privacy", block ? "enable" : "disable",
                String.valueOf(android.os.Process.myUid() / 100000), "microphone"
        };
        long began = SystemClock.elapsedRealtime();
        java.lang.Process process = shizukuProcess(cmd);
        int exit = process.waitFor();
        rec(what + " microphone: exit=" + exit + ", took "
                + (SystemClock.elapsedRealtime() - began) + " ms");
        return exit == 0;
    }

    // ---- Rambler log watcher ----

    private static void startWatcher() {
        synchronized (MicUnblockRuntime.class) {
            if (watcherThread != null && watcherThread.isAlive()) {
                return;
            }
            Thread thread = new Thread(MicUnblockRuntime::watchLog, "MicUnblockLog");
            thread.setDaemon(true);
            watcherThread = thread;
            // A fresh watcher needs a moment before it can echo a heartbeat.
            lastWatcherCheck = SystemClock.elapsedRealtime();
            rec("log watcher: starting thread");
            thread.start();
        }
    }

    /**
     * Logcat can silently stop delivering lines. Now and then (only when the keyboard shows) log a
     * heartbeat line through the same filter: if the watcher does not see it, restart logcat.
     */
    private static void checkWatcher() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastWatcherCheck < WATCHER_CHECK_MS) {
            return;
        }
        lastWatcherCheck = now;
        final long seq = hbSeq + 1L;
        hbSeq = seq;
        Log.i(TAG, "heartbeat " + seq);
        MAIN.postDelayed(() -> {
            if (hbSeen < seq) {
                rec("log watcher: heartbeat " + seq + " not seen, restarting logcat");
                Log.w(TAG, "log watcher is silent, restarting logcat");
                Process p = logProcess;
                if (p != null) {
                    p.destroy();
                }
            } else {
                rec("log watcher: heartbeat " + seq + " ok");
            }
        }, WATCHER_REPLY_MS);
    }

    private static void watchLog() {
        while (true) {
            Process process = null;
            long pause = 500L;
            long started = SystemClock.elapsedRealtime();
            try {
                // AgenticDictationExtension at every level (in case its lines are not Info), plus
                // our own Info lines for the heartbeat.
                process = new ProcessBuilder(
                        "logcat", "-T", "1", "-v", "brief",
                        AGENTIC_TAG + ":V", TAG + ":I", "*:S")
                        .redirectErrorStream(true)
                        .start();
                logProcess = process;
                rec("log watcher: logcat started");
                // logcat first replays the last line of the buffer: ignore the first line when it
                // arrives right away, so an old activation does not unblock the microphone.
                long replayUntil = SystemClock.elapsedRealtime() + 1_000L;
                boolean first = true;
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(process.getInputStream()));
                String line;
                while ((line = reader.readLine()) != null) {
                    if (first) {
                        first = false;
                        if (SystemClock.elapsedRealtime() < replayUntil) {
                            rec("log watcher: first line ignored (replay): " + line);
                            continue;
                        }
                    }
                    onLogLine(line);
                }
                rec("log watcher: logcat ended after "
                        + (SystemClock.elapsedRealtime() - started) + " ms");
            } catch (Throwable t) {
                rec("log watcher failed: " + t);
                Log.w(TAG, "log watcher failed", t);
                pause = 30_000L;
            } finally {
                if (process != null) {
                    process.destroy();
                }
            }
            if (SystemClock.elapsedRealtime() - started < 5_000L) {
                // logcat exits right away (blocked, or not available): do not spin.
                pause = Math.max(pause, 30_000L);
            }
            try {
                Thread.sleep(pause);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private static void onLogLine(String line) {
        try {
            if (line.contains(AGENTIC_TAG)) {
                // Rambler's own lines, as they arrive (they show what it logs on each tap).
                rec("rambler log: " + line);
                if (line.contains("onActivate: activating")) {
                    onAgenticActivated();
                } else if (line.contains("onDeactivate") || line.contains("abortVoiceSession")) {
                    onAgenticDeactivated();
                }
            } else {
                int at = line.indexOf("heartbeat ");
                if (at >= 0 && line.contains(TAG)) {
                    long seq = Long.parseLong(line.substring(at + "heartbeat ".length()).trim());
                    if (seq > hbSeen) {
                        hbSeen = seq;
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "onLogLine failed", t);
        }
    }

    // ---- diagnostic log file ----

    /**
     * Adds one line to the in-memory ring. It is deliberately NOT sent to logcat: Rambler's own
     * lines are copied into it, and the watcher would read them back as new activations.
     */
    private static void rec(String message) {
        try {
            String text = message;
            if (text.length() > LOG_MAX_LINE_CHARS) {
                text = text.substring(0, LOG_MAX_LINE_CHARS) + "...";
            }
            synchronized (LOG_LINES) {
                LOG_LINES.addLast(LOG_TIME.format(new Date()) + " " + text);
                while (LOG_LINES.size() > LOG_MAX_LINES) {
                    LOG_LINES.removeFirst();
                }
            }
            if (flushScheduled.compareAndSet(false, true)) {
                MAIN.postDelayed(FLUSH, LOG_FLUSH_DELAY_MS);
            }
        } catch (Throwable ignored) {
            // The log must never break anything.
        }
    }

    /** Writes the ring to LOG_FILE through Shizuku (shell can write to /sdcard/Download). */
    private static void writeLog() {
        try {
            if (!Shizuku.pingBinder() || Shizuku.isPreV11()
                    || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                // Try again later; the lines stay in the ring meanwhile.
                if (flushRetries++ < LOG_MAX_RETRIES
                        && flushScheduled.compareAndSet(false, true)) {
                    MAIN.postDelayed(FLUSH, LOG_RETRY_DELAY_MS);
                }
                return;
            }
            flushRetries = 0;

            StringBuilder sb = new StringBuilder();
            sb.append("Gboard mic patch log (oldest first, last ")
                    .append(LOG_MAX_LINES).append(" lines)\n");
            synchronized (LOG_LINES) {
                for (String line : LOG_LINES) {
                    sb.append(line).append('\n');
                }
            }
            byte[] data = sb.toString().getBytes(StandardCharsets.UTF_8);

            java.lang.Process p = shizukuProcess(new String[]{"sh", "-c", "cat > " + LOG_FILE});
            OutputStream out = p.getOutputStream();
            out.write(data);
            out.close();
            int exit = p.waitFor();
            if (exit != 0) {
                Log.w(TAG, "writing the log file failed, exit=" + exit);
            }
        } catch (Throwable t) {
            Log.w(TAG, "writeLog failed", t);
        }
    }
}
