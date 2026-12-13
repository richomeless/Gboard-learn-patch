package app.template.extension.lwhub;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * The single "LW patch" entry of Gboard's settings opens this screen. It lists the screens of this
 * patch bundle ("Learned words", "App keyboard language"). A row is shown only when the patch that
 * owns the screen was applied (its activity is declared in the manifest).
 */
public class LwPatchHubActivity extends Activity {
    private static final String LEARNED_WORDS_ACTIVITY =
            "app.template.extension.learnwords.LearnedWordsBackupActivity";
    private static final String APP_LANGUAGE_ACTIVITY =
            "app.template.extension.applanguage.AppLanguageActivity";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("LW patch");

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(8), dp(8), dp(8), dp(8));

        int rows = 0;
        if (exists(LEARNED_WORDS_ACTIVITY)) {
            column.addView(row("Learned words",
                    "Back up, restore and view the words Gboard learned from your typing",
                    LEARNED_WORDS_ACTIVITY));
            rows++;
        }
        if (exists(APP_LANGUAGE_ACTIVITY)) {
            column.addView(row("App keyboard language",
                    "Choose the keyboard language Gboard uses in each app",
                    APP_LANGUAGE_ACTIVITY));
            rows++;
        }
        if (rows == 0) {
            TextView empty = new TextView(this);
            empty.setText("Nothing here: no screens of this patch are enabled.");
            empty.setPadding(dp(16), dp(24), dp(16), dp(24));
            column.addView(empty);
        }

        ScrollView scroll = new ScrollView(this);
        scroll.addView(column, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
    }

    private boolean exists(String className) {
        try {
            getPackageManager().getActivityInfo(new ComponentName(getPackageName(), className), 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private View row(String title, String summary, String className) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(16), dp(16), dp(16), dp(16));
        TypedValue background = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, background, true)) {
            row.setBackgroundResource(background.resourceId);
        }
        row.setClickable(true);

        TextView name = new TextView(this);
        name.setText(title);
        name.setTextSize(18);
        TextView hint = new TextView(this);
        hint.setText(summary);
        hint.setTextSize(13);
        hint.setAlpha(0.6f);
        row.addView(name);
        row.addView(hint);

        row.setOnClickListener(v -> {
            try {
                startActivity(new Intent().setClassName(getPackageName(), className));
            } catch (Throwable ignored) {
                // The screen is not available.
            }
        });
        return row;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }
}
