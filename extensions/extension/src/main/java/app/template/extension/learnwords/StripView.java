package app.template.extension.learnwords;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * The suggestion strip: one bar drawn over Gboard's own suggestion row while at least one
 * learned word matches what is being typed. Same overlay idea as the Simple Calculator patch of
 * jasonwu1994/Gboard-patches (GPL-3.0): find the keyboard panel inside Gboard's InputView and
 * put the bar at its top. Main thread only.
 */
final class StripView {
    static final String TAG = "gboard-learn-strip";
    private static final String INPUT_VIEW_SUFFIX = ".inputview.InputView";
    private static final int STRIP_HEIGHT_DP = 44;
    private static final int TOP_OFFSET_DP = 2;

    interface OnPick {
        void pick(String word);
    }

    private static WeakReference<View> lastRoot = new WeakReference<>(null);
    private static List<String> lastWords = new ArrayList<>();
    private static boolean lastRtl;

    private StripView() {
    }

    /** Gboard's InputView (a FrameLayout) inside the keyboard window, or null. */
    static FrameLayout findHost(InputMethodService service) {
        if (service == null || service.getWindow() == null) {
            return null;
        }
        Window window = service.getWindow().getWindow();
        return window == null ? null : findInputView(window.getDecorView(), 0);
    }

    private static FrameLayout findInputView(View view, int depth) {
        if (view == null || depth > 14) {
            return null;
        }
        if (view instanceof FrameLayout && view.getClass().getName().endsWith(INPUT_VIEW_SUFFIX)) {
            return (FrameLayout) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                FrameLayout found = findInputView(group.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** Shows the bar; returns false when the keyboard panel could not be located. */
    static boolean show(FrameLayout host, List<String> words, boolean rtl, OnPick onPick) {
        View existing = lastRoot.get();
        if (existing != null && existing.getParent() == host && words.equals(lastWords)
                && rtl == lastRtl) {
            return true;
        }
        removeFrom(host);

        Context context = host.getContext();
        int[] hostLocation = new int[2];
        host.getLocationOnScreen(hostLocation);
        int keyboardTop = findKeyboardTop(host, host, hostLocation[1], Integer.MAX_VALUE, 0);
        if (keyboardTop == Integer.MAX_VALUE) {
            return false;
        }

        boolean dark = (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        int surface = dark ? 0xFF2A2B2E : 0xFFF1F3F4;
        int text = dark ? Color.WHITE : 0xFF202124;
        int divider = dark ? 0x40FFFFFF : 0x33000000;

        LinearLayout root = new LinearLayout(context);
        root.setTag(TAG);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setLayoutDirection(rtl ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        root.setClickable(true);
        root.setElevation(dp(context, 24));
        GradientDrawable background = new GradientDrawable();
        background.setColor(surface);
        background.setCornerRadius(dp(context, 12));
        root.setBackground(background);

        for (int i = 0; i < words.size(); i++) {
            if (i > 0) {
                View line = new View(context);
                line.setBackgroundColor(divider);
                LinearLayout.LayoutParams lineParams =
                        new LinearLayout.LayoutParams(dp(context, 1), dp(context, 22));
                root.addView(line, lineParams);
            }
            final String word = words.get(i);
            TextView chip = new TextView(context);
            chip.setText(word);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
            chip.setTextColor(text);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setEllipsize(TextUtils.TruncateAt.END);
            chip.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
            chip.setPadding(dp(context, 8), 0, dp(context, 8), 0);
            chip.setClickable(true);
            chip.setOnClickListener(v -> onPick.pick(word));
            root.addView(chip, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }

        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(context, STRIP_HEIGHT_DP));
        params.gravity = Gravity.TOP;
        params.topMargin = Math.max(0, keyboardTop - hostLocation[1] + dp(context, TOP_OFFSET_DP));
        host.addView(root, params);
        root.bringToFront();

        lastRoot = new WeakReference<>(root);
        lastWords = new ArrayList<>(words);
        lastRtl = rtl;
        return true;
    }

    static void removeFrom(FrameLayout host) {
        lastRoot = new WeakReference<>(null);
        lastWords = new ArrayList<>();
        if (host == null) {
            return;
        }
        for (int i = host.getChildCount() - 1; i >= 0; i--) {
            View child = host.getChildAt(i);
            if (child != null && TAG.equals(child.getTag())) {
                host.removeViewAt(i);
            }
        }
    }

    /** Top edge (screen y) of the keyboard panel: the highest wide, tall view that reaches the bottom. */
    private static int findKeyboardTop(FrameLayout host, View current, int hostTop,
            int best, int depth) {
        if (current == null || depth > 16 || current.getVisibility() != View.VISIBLE
                || !current.isAttachedToWindow()) {
            return best;
        }
        if (current != host
                && current.getWidth() >= Math.round(host.getWidth() * 0.85f)
                && current.getHeight() >= dp(host.getContext(), 160)) {
            int[] location = new int[2];
            current.getLocationOnScreen(location);
            int hostBottom = hostTop + host.getHeight();
            if (location[1] >= hostTop + host.getHeight() / 3
                    && location[1] + current.getHeight() >= hostBottom - dp(host.getContext(), 48)) {
                best = Math.min(best, location[1]);
            }
        }
        if (current instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) current;
            for (int i = 0; i < group.getChildCount(); i++) {
                best = findKeyboardTop(host, group.getChildAt(i), hostTop, best, depth + 1);
            }
        }
        return best;
    }

    private static int dp(Context context, int value) {
        float density = context.getResources().getDisplayMetrics().density;
        return Math.max(1, Math.round(value * density));
    }
}
