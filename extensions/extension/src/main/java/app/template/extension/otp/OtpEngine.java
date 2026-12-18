package app.template.extension.otp;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

/**
 * Takes the text of a notification, finds the code with {@link OtpRules} and puts it in the
 * clipboard.
 *
 *  - The same code from the same app is copied once per two minutes (apps often post a
 *    notification again when something else changes).
 *  - The clip is marked sensitive (Android 13+ hides it in the clipboard preview).
 *  - After one minute the clipboard is cleared, but only if it still holds that code.
 *  - The code itself is never written to the log.
 */
final class OtpEngine {
    private static final String TAG = "OtpAutoCopy";
    private static final long REPEAT_GUARD_MS = 120_000L;
    private static final long CLEAR_AFTER_MS = 60_000L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static String lastCode;
    private static String lastPackage;
    private static long lastCopyAt;
    private static Runnable clearTask;

    private OtpEngine() {
    }

    static void copyFrom(Context context, String pkg, CharSequence text) {
        String code = OtpRules.extract(text == null ? null : text.toString());
        if (code == null) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        synchronized (OtpEngine.class) {
            if (code.equals(lastCode) && pkg.equals(lastPackage) && now - lastCopyAt < REPEAT_GUARD_MS) {
                return;
            }
            lastCode = code;
            lastPackage = pkg;
            lastCopyAt = now;
        }
        final Context app = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        final String copied = code;
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                copy(app, copied);
            }
        });
    }

    private static void copy(Context context, String code) {
        try {
            ClipboardManager clipboard =
                    (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null) {
                return;
            }
            ClipData clip = ClipData.newPlainText("OTP", code);
            if (Build.VERSION.SDK_INT >= 33) {
                PersistableBundle extras = new PersistableBundle();
                extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
                clip.getDescription().setExtras(extras);
            }
            clipboard.setPrimaryClip(clip);
            Toast.makeText(context, "\u062A\u0645 \u0646\u0633\u062E \u0627\u0644\u0631\u0645\u0632 " + code, Toast.LENGTH_SHORT).show();
            scheduleClear(context, clipboard, code);
        } catch (Throwable t) {
            Log.w(TAG, "copy failed", t);
        }
    }

    private static void scheduleClear(final Context context, final ClipboardManager clipboard,
                                      final String code) {
        if (clearTask != null) {
            MAIN.removeCallbacks(clearTask);
        }
        clearTask = new Runnable() {
            @Override
            public void run() {
                clearIfStillThere(context, clipboard, code);
            }
        };
        MAIN.postDelayed(clearTask, CLEAR_AFTER_MS);
    }

    private static void clearIfStillThere(Context context, ClipboardManager clipboard, String code) {
        try {
            ClipData current = clipboard.getPrimaryClip();
            if (current == null || current.getItemCount() == 0) {
                return;
            }
            CharSequence value = current.getItemAt(0).coerceToText(context);
            if (value == null || !code.equals(value.toString())) {
                return; // The user copied something else meanwhile.
            }
            if (Build.VERSION.SDK_INT >= 28) {
                clipboard.clearPrimaryClip();
            } else {
                clipboard.setPrimaryClip(ClipData.newPlainText("", ""));
            }
            synchronized (OtpEngine.class) {
                // A resend of the same code must be copied again.
                if (code.equals(lastCode)) {
                    lastCode = null;
                }
            }
        } catch (Throwable ignored) {
            // Reading the clipboard can be refused; then it is simply left alone.
        }
    }
}
