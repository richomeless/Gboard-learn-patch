package app.template.extension.termuxenglish;

import android.content.Context;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.os.IBinder;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.InputMethodSubtype;

import java.util.List;
import java.util.Locale;

/**
 * Called from the hook the "English keyboard in Termux" patch adds to Gboard's
 * onStartInputView. When the keyboard opens in Termux it switches Gboard to its English keyboard
 * (if it is not already on it). Never throws into Gboard.
 */
public final class TermuxEnglishRuntime {
    private static final String TERMUX_PACKAGE = "com.termux";

    private TermuxEnglishRuntime() {
    }

    public static void onInputViewStarted(Object receiver, EditorInfo info, boolean restarting) {
        try {
            // Only when the keyboard is newly shown, so a language you pick by hand while the same
            // field stays focused is not switched back.
            if (restarting || info == null || !(receiver instanceof InputMethodService)) {
                return;
            }
            if (!TERMUX_PACKAGE.equals(info.packageName)) {
                return;
            }
            switchToEnglish((InputMethodService) receiver);
        } catch (Throwable ignored) {
            // Never break typing.
        }
    }

    private static void switchToEnglish(InputMethodService ime) {
        InputMethodManager imm =
                (InputMethodManager) ime.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm == null) {
            return;
        }
        if (isEnglishKeyboard(imm.getCurrentInputMethodSubtype())) {
            return;
        }
        InputMethodInfo self = null;
        List<InputMethodInfo> enabled = imm.getEnabledInputMethodList();
        if (enabled != null) {
            for (InputMethodInfo candidate : enabled) {
                if (ime.getPackageName().equals(candidate.getPackageName())) {
                    self = candidate;
                    break;
                }
            }
        }
        if (self == null) {
            return;
        }
        List<InputMethodSubtype> subtypes = imm.getEnabledInputMethodSubtypeList(self, true);
        InputMethodSubtype target = null;
        if (subtypes != null) {
            for (InputMethodSubtype subtype : subtypes) {
                if (isEnglishKeyboard(subtype)) {
                    target = subtype;
                    break;
                }
            }
        }
        if (target == null) {
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                ime.switchInputMethod(self.getId(), target);
                return;
            }
        } catch (Throwable ignored) {
            // Try the older call below.
        }
        IBinder token = ime.getWindow().getWindow().getAttributes().token;
        imm.setInputMethodAndSubtype(token, self.getId(), target);
    }

    private static boolean isEnglishKeyboard(InputMethodSubtype subtype) {
        if (subtype == null) {
            return false;
        }
        String mode = subtype.getMode();
        if (mode != null && !mode.isEmpty() && !"keyboard".equals(mode)) {
            return false;
        }
        String tag = subtype.getLanguageTag();
        if (tag == null || tag.isEmpty()) {
            tag = subtype.getLocale();
        }
        return tag != null && tag.toLowerCase(Locale.ROOT).startsWith("en");
    }
}
