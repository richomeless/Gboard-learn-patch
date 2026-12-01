package app.template.extension.learnwords;

import android.content.Context;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;
import java.util.List;

/**
 * Entry points called from the three hooks the patch adds to Gboard's input service
 * (onStartInputView, onUpdateSelection, onWindowHidden). Never throws into Gboard.
 *
 * While typing: when a word is finished it is learned; when the word being typed matches learned
 * words, a bar with up to three of them is shown over Gboard's suggestion row. Tapping one replaces
 * what was typed with the word and a space.
 */
public final class LearnWordsRuntime {
    private static final int MAX_SUGGESTIONS = 3;
    private static final int MIN_PREFIX_LETTERS = 2;

    private static final WordStore STORE = new WordStore();
    private static final LearnSession SESSION = new LearnSession();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static WeakReference<InputMethodService> service = new WeakReference<>(null);
    private static WeakReference<FrameLayout> host = new WeakReference<>(null);
    private static boolean fieldAllowed;
    private static boolean refreshQueued;

    private static final Runnable REFRESH = () -> {
        refreshQueued = false;
        try {
            refresh();
        } catch (Throwable t) {
            hideNow();
        }
    };

    private static final Runnable HIDE = LearnWordsRuntime::hideNow;

    private LearnWordsRuntime() {
    }

    public static void onInputViewStarted(Object receiver, EditorInfo info) {
        try {
            if (!(receiver instanceof InputMethodService)) {
                return;
            }
            InputMethodService ime = (InputMethodService) receiver;
            service = new WeakReference<>(ime);
            host = new WeakReference<>(null);
            fieldAllowed = isLearnableField(info);
            SESSION.reset();
            hideNow();
            if (fieldAllowed) {
                Context app = ime.getApplicationContext();
                STORE.open(app != null ? app : ime);
            }
        } catch (Throwable ignored) {
            // Never break typing.
        }
    }

    public static void onSelectionUpdated(Object receiver, int selectionStart, int selectionEnd) {
        try {
            if (!fieldAllowed || !(receiver instanceof InputMethodService)) {
                return;
            }
            if (selectionStart < 0 || selectionStart != selectionEnd) {
                SESSION.reset();
                MAIN.post(HIDE);
                return;
            }
            if (!refreshQueued) {
                refreshQueued = true;
                MAIN.post(REFRESH);
            }
        } catch (Throwable ignored) {
            // Never break typing.
        }
    }

    public static void onInputWindowHidden() {
        try {
            hideNow();
            SESSION.reset();
            fieldAllowed = false;
            host = new WeakReference<>(null);
            service = new WeakReference<>(null);
        } catch (Throwable ignored) {
            // Never break typing.
        }
    }

    // ---- Backup bridge, used by the "Learned words" settings screen (background thread). ----

    /** Loads the saved words if needed and waits for them. False when storage is not ready. */
    public static boolean prepareForBackup(Context context) {
        Context app = context.getApplicationContext();
        STORE.open(app != null ? app : context);
        return STORE.awaitReady(8000);
    }

    public static int learnedWordCount() {
        return STORE.size();
    }

    /** All learned words as a JSON backup. */
    public static String exportLearnedWords() throws org.json.JSONException {
        return WordBackup.toJson(STORE.snapshot());
    }

    /** Merges a JSON backup into the learned words. Returns how many words were added or changed. */
    public static int importLearnedWords(String json) throws org.json.JSONException {
        return STORE.merge(WordBackup.fromJson(json));
    }

    private static void refresh() {
        InputMethodService ime = service.get();
        if (ime == null || !fieldAllowed) {
            hideNow();
            return;
        }
        InputConnection connection = ime.getCurrentInputConnection();
        CharSequence before = connection == null
                ? null : connection.getTextBeforeCursor(LearnSession.WINDOW, 0);
        if (before == null) {
            hideNow();
            return;
        }
        String learned = SESSION.onTextBeforeCursor(before);
        if (learned != null) {
            STORE.learn(learned, System.currentTimeMillis());
        }
        String prefix = WordText.currentPrefix(before);
        if (prefix == null || WordText.letterCount(prefix) < MIN_PREFIX_LETTERS) {
            hideNow();
            return;
        }
        List<String> words = STORE.suggest(prefix, MAX_SUGGESTIONS);
        if (words.isEmpty()) {
            hideNow();
            return;
        }
        for (int i = 0; i < words.size(); i++) {
            words.set(i, WordText.applyCase(prefix, words.get(i)));
        }
        FrameLayout inputView = resolveHost(ime);
        if (inputView == null
                || !StripView.show(inputView, words, WordText.hasArabic(prefix),
                        LearnWordsRuntime::accept)) {
            hideNow();
        }
    }

    private static void accept(String word) {
        try {
            InputMethodService ime = service.get();
            InputConnection connection = ime == null ? null : ime.getCurrentInputConnection();
            if (connection == null) {
                return;
            }
            CharSequence before = connection.getTextBeforeCursor(LearnSession.WINDOW, 0);
            String prefix = before == null ? null : WordText.currentPrefix(before);
            if (prefix == null) {
                hideNow();
                return;
            }
            connection.beginBatchEdit();
            try {
                connection.finishComposingText();
                connection.deleteSurroundingText(prefix.length(), 0);
                connection.commitText(word + " ", 1);
            } finally {
                connection.endBatchEdit();
            }
            hideNow();
        } catch (Throwable t) {
            hideNow();
        }
    }

    private static FrameLayout resolveHost(InputMethodService ime) {
        FrameLayout cached = host.get();
        if (cached != null && cached.isAttachedToWindow()) {
            return cached;
        }
        FrameLayout found = StripView.findHost(ime);
        host = new WeakReference<>(found);
        return found;
    }

    private static void hideNow() {
        try {
            StripView.removeFrom(host.get());
        } catch (Throwable ignored) {
            // Nothing to clean up.
        }
    }

    /** Plain text fields only: no passwords, e-mail or URL fields, nothing the app marks private. */
    private static boolean isLearnableField(EditorInfo info) {
        if (info == null) {
            return false;
        }
        int type = info.inputType;
        if ((type & InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) {
            return false;
        }
        int variation = type & InputType.TYPE_MASK_VARIATION;
        if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                || variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
                || variation == InputType.TYPE_TEXT_VARIATION_URI) {
            return false;
        }
        if ((type & InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0) {
            return false;
        }
        return (info.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) == 0;
    }
}
