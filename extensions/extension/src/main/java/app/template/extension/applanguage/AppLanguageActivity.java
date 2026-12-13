package app.template.extension.applanguage;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodSubtype;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Gboard settings screen "App keyboard language": every app with a launcher icon, and next to it
 * the keyboard language Gboard should switch to in that app (or "Default" to leave it alone). The
 * languages offered are the keyboards enabled in Gboard on this phone.
 */
public class AppLanguageActivity extends Activity {
    private static final class AppItem {
        String pkg;
        String label;
        Drawable icon;
    }

    private final List<AppItem> allApps = new ArrayList<>();
    private final List<AppItem> shown = new ArrayList<>();
    private final List<String> optionTags = new ArrayList<>();
    private final List<String> optionNames = new ArrayList<>();
    private Map<String, String> chosen = new HashMap<>();
    private BaseAdapter adapter;
    private TextView status;
    private String query = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("App keyboard language");

        chosen = AppLanguageStore.read(this);
        loadOptions();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(8), dp(12), 0);

        TextView hint = new TextView(this);
        hint.setText("Pick the keyboard language Gboard switches to in each app. "
                + "\"Default\" leaves the keyboard as it is.");
        hint.setAlpha(0.7f);
        hint.setPadding(dp(4), dp(4), dp(4), dp(8));
        root.addView(hint);

        EditText search = new EditText(this);
        search.setHint("Search apps");
        search.setSingleLine(true);
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                query = s.toString().trim().toLowerCase(Locale.ROOT);
                applyFilter();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
        root.addView(search);

        status = new TextView(this);
        status.setText("Loading apps...");
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, dp(24), 0, dp(24));
        root.addView(status);

        ListView list = new ListView(this);
        adapter = new AppAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < shown.size()) {
                chooseLanguage(shown.get(position));
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        loadApps();
    }

    private void loadOptions() {
        Set<String> seen = new HashSet<>();
        for (InputMethodSubtype subtype : KeyboardLanguages.enabledKeyboards(this)) {
            String tag = KeyboardLanguages.tagOf(subtype);
            if (seen.add(tag.toLowerCase(Locale.ROOT))) {
                optionTags.add(tag);
                optionNames.add(languageName(tag));
            }
        }
    }

    private static String languageName(String tag) {
        String name = Locale.forLanguageTag(tag).getDisplayName();
        return name == null || name.isEmpty() ? tag : name;
    }

    private void loadApps() {
        new Thread(() -> {
            List<AppItem> found = new ArrayList<>();
            try {
                PackageManager pm = getPackageManager();
                Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                Set<String> seen = new HashSet<>();
                for (ResolveInfo info : pm.queryIntentActivities(launcher, 0)) {
                    String pkg = info.activityInfo.packageName;
                    if (pkg.equals(getPackageName()) || !seen.add(pkg)) {
                        continue;
                    }
                    AppItem item = new AppItem();
                    item.pkg = pkg;
                    CharSequence label = info.loadLabel(pm);
                    item.label = label == null ? pkg : label.toString();
                    item.icon = info.loadIcon(pm);
                    found.add(item);
                }
            } catch (Throwable ignored) {
                // Show whatever was found.
            }
            runOnUiThread(() -> {
                allApps.clear();
                allApps.addAll(found);
                status.setVisibility(View.GONE);
                applyFilter();
            });
        }).start();
    }

    private void applyFilter() {
        shown.clear();
        for (AppItem item : allApps) {
            if (query.isEmpty() || item.label.toLowerCase(Locale.ROOT).contains(query)
                    || item.pkg.toLowerCase(Locale.ROOT).contains(query)) {
                shown.add(item);
            }
        }
        Collections.sort(shown, new Comparator<AppItem>() {
            @Override
            public int compare(AppItem a, AppItem b) {
                boolean ca = chosen.containsKey(a.pkg);
                boolean cb = chosen.containsKey(b.pkg);
                if (ca != cb) {
                    return ca ? -1 : 1;
                }
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        adapter.notifyDataSetChanged();
    }

    private void chooseLanguage(AppItem item) {
        String[] names = new String[optionNames.size() + 1];
        names[0] = "Default";
        for (int i = 0; i < optionNames.size(); i++) {
            names[i + 1] = optionNames.get(i);
        }
        int checked = 0;
        String current = chosen.get(item.pkg);
        if (current != null) {
            for (int i = 0; i < optionTags.size(); i++) {
                if (optionTags.get(i).equalsIgnoreCase(current)) {
                    checked = i + 1;
                    break;
                }
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(item.label)
                .setSingleChoiceItems(names, checked, (dialog, which) -> {
                    if (which == 0) {
                        chosen.remove(item.pkg);
                    } else {
                        chosen.put(item.pkg, optionTags.get(which - 1));
                    }
                    AppLanguageStore.write(this, chosen);
                    dialog.dismiss();
                    applyFilter();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private String choiceLabel(String pkg) {
        String tag = chosen.get(pkg);
        if (tag == null) {
            return "Default";
        }
        for (int i = 0; i < optionTags.size(); i++) {
            if (optionTags.get(i).equalsIgnoreCase(tag)) {
                return optionNames.get(i);
            }
        }
        return languageName(tag);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }

    private final class AppAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return shown.size();
        }

        @Override
        public Object getItem(int position) {
            return shown.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            if (convertView instanceof LinearLayout) {
                row = (LinearLayout) convertView;
            } else {
                row = new LinearLayout(AppLanguageActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(4), dp(10), dp(4), dp(10));

                ImageView icon = new ImageView(AppLanguageActivity.this);
                row.addView(icon, new LinearLayout.LayoutParams(dp(40), dp(40)));

                LinearLayout texts = new LinearLayout(AppLanguageActivity.this);
                texts.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams textParams =
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                textParams.leftMargin = dp(12);
                TextView name = new TextView(AppLanguageActivity.this);
                name.setTextSize(16);
                name.setSingleLine(true);
                TextView pkg = new TextView(AppLanguageActivity.this);
                pkg.setTextSize(11);
                pkg.setAlpha(0.55f);
                pkg.setSingleLine(true);
                texts.addView(name);
                texts.addView(pkg);
                row.addView(texts, textParams);

                TextView choice = new TextView(AppLanguageActivity.this);
                choice.setTextSize(14);
                choice.setPadding(dp(8), 0, dp(4), 0);
                row.addView(choice);
            }
            AppItem item = shown.get(position);
            ((ImageView) row.getChildAt(0)).setImageDrawable(item.icon);
            LinearLayout texts = (LinearLayout) row.getChildAt(1);
            ((TextView) texts.getChildAt(0)).setText(item.label);
            ((TextView) texts.getChildAt(1)).setText(item.pkg);
            TextView choice = (TextView) row.getChildAt(2);
            choice.setText(choiceLabel(item.pkg));
            choice.setAlpha(chosen.containsKey(item.pkg) ? 1f : 0.55f);
            return row;
        }
    }
}
