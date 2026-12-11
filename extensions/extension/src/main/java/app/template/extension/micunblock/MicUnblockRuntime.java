package app.template.extension.micunblock;

import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    // One thread, so unblock / block commands always run in the order they were requested.
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();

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

    // Log watcher.
    private static Thread watcherThread;
    private static volatile Process logProcess;
    private static volatile long hbSeq;
    private static volatile long hbSeen;

    private static boolean permissionAsked;
    private static boolean listenerAdded;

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
            startWatcher();
            checkWatcher();
            kick();
        } catch (Throwable t) {
            Log.w(TAG, "start failed", t);
        }
    }

    /** Hook in the handler of Gboard's key events: keyCode is the code of the pressed key. */
    public static void onVoiceKey(int keyCode) {
        try {
            if (keyCode == KEY_LAUNCH_VOICE) {
                Log.i(TAG, "event: voice key");
                launchDeadline = SystemClock.elapsedRealtime() + LAUNCH_TIMEOUT_MS;
                launchPending = true;
                kick();
            } else if (keyCode == KEY_STOP_VOICE) {
                Log.i(TAG, "event: stop key");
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
            Log.i(TAG, "event: dictating=" + on);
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
        Log.i(TAG, "event: rambler on");
        adSince = SystemClock.elapsedRealtime();
        adActive = true;
        launchPending = false;
        kick();
    }

    private static void onAgenticDeactivated() {
        // The extension also logs its deactivation lines when the keyboard just reappears, so
        // only react to the ones that follow an activation.
        if (!adActive) {
            return;
        }
        Log.i(TAG, "event: rambler off");
        adActive = false;
        kick();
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
                Log.w(TAG, "command failed", t);
            }
            if (ok) {
                failStreak = 0;
            } else {
                failStreak++;
                // A failed block leaves the microphone unblocked, so the loop keeps trying.
                target = block ? UNBLOCKED : UNKNOWN;
            }
        });
    }

    /** Returns true when the command ran. Asks Shizuku for permission the first time. */
    private static boolean setBlocked(boolean block) throws Exception {
        if (!Shizuku.pingBinder() || Shizuku.isPreV11()) {
            Log.w(TAG, "Shizuku is not running");
            return false;
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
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
        // Shizuku.newProcess is private in the 13.x API, but still works through reflection.
        Method newProcess = Shizuku.class.getDeclaredMethod(
                "newProcess", String[].class, String[].class, String.class);
        newProcess.setAccessible(true);
        java.lang.Process process = (java.lang.Process) newProcess.invoke(null, cmd, null, null);
        int exit = process.waitFor();
        Log.i(TAG, (block ? "block" : "unblock") + " microphone, exit=" + exit);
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
                Log.w(TAG, "log watcher is silent, restarting logcat");
                Process p = logProcess;
                if (p != null) {
                    p.destroy();
                }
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
                            continue;
                        }
                    }
                    onLogLine(line);
                }
            } catch (Throwable t) {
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
}
