package app.template.extension.micunblock;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * "Mic log" settings screen: shows the diagnostic log of "Auto unblock microphone" and lets you
 * copy it to the clipboard, share it as text, refresh it or clear it. Nothing is written to the
 * Downloads folder any more.
 */
public final class MicLogActivity extends Activity {
    /** Only the last lines are drawn on screen (copy / share always use the whole log). */
    private static final int PREVIEW_LINES = 120;

    private boolean night;
    private TextView summaryView;
    private TextView logView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        setTheme(night
                ? android.R.style.Theme_DeviceDefault_NoActionBar
                : android.R.style.Theme_DeviceDefault_Light_NoActionBar);
        super.onCreate(savedInstanceState);
        setTitle("Mic log");
        configureWindow();
        setContentView(buildContent());
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (logView != null) {
            refresh();
        }
    }

    // ---- actions ----

    private String fullLog() {
        return MicUnblockRuntime.getLogText(this);
    }

    private void refresh() {
        String log = fullLog();
        String[] lines = log.isEmpty() ? new String[0] : log.split("\n");
        summaryView.setText(lines.length == 0
                ? "The log is empty."
                : lines.length + " lines" + (lines.length > PREVIEW_LINES
                        ? " (showing the last " + PREVIEW_LINES + ")" : ""));
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, lines.length - PREVIEW_LINES); i < lines.length; i++) {
            sb.append(lines[i]).append('\n');
        }
        logView.setText(sb.toString());
    }

    private void copyLog() {
        String log = fullLog();
        if (log.isEmpty()) {
            Toast.makeText(this, "The log is empty", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            clipboard.setPrimaryClip(ClipData.newPlainText("Gboard mic log", log));
            Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "Could not copy the log", Toast.LENGTH_SHORT).show();
        }
    }

    private void shareLog() {
        String log = fullLog();
        if (log.isEmpty()) {
            Toast.makeText(this, "The log is empty", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_SUBJECT, "Gboard mic log");
            send.putExtra(Intent.EXTRA_TEXT, log);
            startActivity(Intent.createChooser(send, "Share log"));
        } catch (Throwable t) {
            Toast.makeText(this, "Could not share the log", Toast.LENGTH_SHORT).show();
        }
    }

    private void clearLog() {
        MicUnblockRuntime.clearLog(this);
        Toast.makeText(this, "Log cleared", Toast.LENGTH_SHORT).show();
        refresh();
    }

    // ---- UI ----

    private void configureWindow() {
        Window window = getWindow();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false);
        }
        window.setStatusBarColor(background());
        window.setNavigationBarColor(background());
        View decor = window.getDecorView();
        if (!night && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            int flags = decor.getSystemUiVisibility() | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            decor.setSystemUiVisibility(flags);
        }
    }

    private int background() {
        return night ? 0xFF1B1B1F : 0xFFFFFFFF;
    }

    private int textPrimary() {
        return night ? 0xFFEAEAEA : 0xFF1B1B1F;
    }

    private int textSecondary() {
        return night ? 0xFFB5B5BC : 0xFF5F6368;
    }

    private View buildContent() {
        final int pad = dp(20);
        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        root.addView(text("Mic log", 24, true, textPrimary()), wrap(0, 0, 0, dp(8)));
        root.addView(text("Diagnostic log of \"Auto unblock microphone\". If voice typing misbehaves, "
                + "tap Copy log and paste it in the chat.", 15, false, textSecondary()),
                wrap(0, 0, 0, dp(20)));

        root.addView(button("Copy log", v -> copyLog()), wrap(0, 0, 0, dp(12)));
        root.addView(button("Share log", v -> shareLog()), wrap(0, 0, 0, dp(12)));
        root.addView(button("Refresh", v -> refresh()), wrap(0, 0, 0, dp(12)));
        root.addView(button("Clear log", v -> clearLog()), wrap(0, 0, 0, dp(20)));

        summaryView = text("", 16, true, textPrimary());
        root.addView(summaryView, wrap(0, 0, 0, dp(8)));

        logView = text("", 11, false, textSecondary());
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        root.addView(logView, wrap(0, 0, 0, 0));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(background());
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            applyInsets(root, pad, insets);
            return insets;
        });
        return scroll;
    }

    @SuppressWarnings("deprecation")
    private static void applyInsets(View root, int pad, WindowInsets insets) {
        int left;
        int top;
        int right;
        int bottom;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            android.graphics.Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            left = bars.left;
            top = bars.top;
            right = bars.right;
            bottom = bars.bottom;
        } else {
            left = insets.getSystemWindowInsetLeft();
            top = insets.getSystemWindowInsetTop();
            right = insets.getSystemWindowInsetRight();
            bottom = insets.getSystemWindowInsetBottom();
        }
        root.setPadding(pad + left, pad + top, pad + right, pad + bottom);
    }

    private TextView text(String value, int sp, boolean bold, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color);
        if (bold) {
            view.setTypeface(view.getTypeface(), Typeface.BOLD);
        }
        return view;
    }

    private Button button(String label, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setOnClickListener(listener);
        return button;
    }

    private static LinearLayout.LayoutParams wrap(int l, int t, int r, int b) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(l, t, r, b);
        return params;
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }
}
