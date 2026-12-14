package app.template.extension.learnwords;

import android.app.Activity;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import app.template.extension.ui.GboardUi;

/**
 * Shows the words Gboard learned as a grid of small cards (the word and how many times it was
 * used), with a search box, a language filter (All / Arabic / English) and a sort option
 * (most used / newest / A-Z). Opened from the "Learned words" screen. Display only: the learned
 * words themselves are never changed here.
 */
public final class LearnedWordsListActivity extends Activity {
    /** Preferred width of one card; the grid fits as many as the screen allows (3 or 4 on a phone). */
    private static final int CELL_WIDTH_DP = 84;
    private static final int CELL_GAP_DP = 8;
    private static final String LOADING = "Loading...";

    private static final int LANG_OTHER = 0;
    private static final int LANG_AR = 1;
    private static final int LANG_EN = 2;
    /** Filter value that shows every language. */
    private static final int FILTER_ALL = -1;

    private static final int SORT_USED = 0;
    private static final int SORT_NEWEST = 1;
    private static final int SORT_AZ = 2;

    private static final String[] FILTER_LABELS = {"All", "Arabic", "English"};
    private static final int[] FILTER_VALUES = {FILTER_ALL, LANG_AR, LANG_EN};
    private static final String[] SORT_LABELS = {"Most used", "Newest", "A-Z"};

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private GboardUi ui;
    private TextView countView;
    private EditText searchView;
    private GridView grid;
    private TextView[] filterChips;
    private TextView[] sortChips;
    private final WordAdapter adapter = new WordAdapter();

    private int languageFilter = FILTER_ALL;
    private int sortMode = SORT_USED;

    private List<String> words = new ArrayList<>();
    private List<Integer> counts = new ArrayList<>();
    private List<Long> firsts = new ArrayList<>();
    private List<Integer> langs = new ArrayList<>();
    private List<String> keys = new ArrayList<>();
    private List<String> lower = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ui = GboardUi.begin(this);
        super.onCreate(savedInstanceState);
        setTitle("Learned words list");
        ui.configureWindow();
        setContentView(buildContent());
        load();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdown();
    }

    // ---- UI ----

    private interface Picker {
        void pick(int position);
    }

    private View buildContent() {
        LinearLayout root = ui.root("Learned words list");

        countView = ui.hint(LOADING);
        root.addView(countView, ui.wrapParams(0, 0));

        searchView = ui.searchField("Search");
        searchView.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        searchView.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                applyFilter();
            }
        });
        root.addView(searchView, ui.wrapParams(0, 10));

        filterChips = addChipRow(root, FILTER_LABELS, 0, position -> {
            languageFilter = FILTER_VALUES[position];
            styleChips(filterChips, position);
            applyFilter();
            grid.setSelection(0);
        });
        styleChips(filterChips, 0);

        sortChips = addChipRow(root, SORT_LABELS, 0, position -> {
            sortMode = position;
            styleChips(sortChips, position);
            applyFilter();
            grid.setSelection(0);
        });
        styleChips(sortChips, 0);

        grid = new GridView(this);
        grid.setAdapter(adapter);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(ui.dp(CELL_WIDTH_DP));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(ui.dp(CELL_GAP_DP));
        grid.setVerticalSpacing(ui.dp(CELL_GAP_DP));
        grid.setVerticalScrollBarEnabled(false);
        grid.setSelector(new ColorDrawable(0x00000000));
        grid.setClipToPadding(false);
        grid.setPadding(0, 0, 0, ui.dp(24));
        root.addView(grid, ui.fillParams());
        return root;
    }

    /** A row of rounded chips; exactly one is selected at a time. */
    private TextView[] addChipRow(LinearLayout root, String[] labels, int topDp, Picker picker) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView[] chips = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int position = i;
            TextView chip = ui.text(labels[i], 14, ui.textPrimary);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
            chip.setClickable(true);
            chip.setOnClickListener(v -> picker.pick(position));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.setMarginEnd(ui.dp(8));
            row.addView(chip, params);
            chips[i] = chip;
        }
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(row, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, ui.wrapParams(topDp, 10));
        return chips;
    }

    private void styleChips(TextView[] chips, int selected) {
        for (int i = 0; i < chips.length; i++) {
            boolean on = i == selected;
            chips[i].setBackground(ui.shape(on ? ui.accent : ui.card, ui.dp(20)));
            chips[i].setTextColor(on ? ui.background : ui.textPrimary);
        }
    }

    // ---- Data ----

    /** Arabic if it has an Arabic letter, English if it has a Latin letter, otherwise other. */
    private static int languageOf(String word) {
        if (WordText.hasArabic(word)) {
            return LANG_AR;
        }
        for (int i = 0; i < word.length(); ) {
            int cp = word.codePointAt(i);
            if (Character.isLetter(cp) && Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN) {
                return LANG_EN;
            }
            i += Character.charCount(cp);
        }
        return LANG_OTHER;
    }

    private void load() {
        io.execute(() -> {
            final List<String> loaded = new ArrayList<>();
            final List<Integer> loadedCounts = new ArrayList<>();
            final List<Long> loadedFirsts = new ArrayList<>();
            final List<Integer> loadedLangs = new ArrayList<>();
            final List<String> loadedKeys = new ArrayList<>();
            final List<String> loadedLower = new ArrayList<>();
            String error = null;
            try {
                if (LearnWordsRuntime.prepareForBackup(this)) {
                    for (Object[] row : LearnWordsRuntime.learnedWordsWithCounts()) {
                        String word = (String) row[0];
                        loaded.add(word);
                        loadedCounts.add((Integer) row[1]);
                        loadedFirsts.add(row.length > 2 && row[2] instanceof Long ? (Long) row[2] : 0L);
                        loadedLangs.add(languageOf(word));
                        loadedKeys.add(WordText.key(word));
                        loadedLower.add(word.toLowerCase(Locale.ROOT));
                    }
                } else {
                    error = "Learned words are not loaded yet. Open this screen again in a moment.";
                }
            } catch (Throwable t) {
                error = "Learned words are not available.";
            }
            final String failure = error;
            main.post(() -> {
                if (isDestroyed()) {
                    return;
                }
                words = loaded;
                counts = loadedCounts;
                firsts = loadedFirsts;
                langs = loadedLangs;
                keys = loadedKeys;
                lower = loadedLower;
                if (failure != null) {
                    countView.setText(failure);
                }
                applyFilter();
            });
        });
    }

    private void applyFilter() {
        String query = searchView.getText().toString().trim();
        String queryKey = WordText.key(query);
        String queryLower = query.toLowerCase(Locale.ROOT);
        List<Integer> shown = new ArrayList<>();
        int inLanguage = 0;
        for (int i = 0; i < words.size(); i++) {
            if (languageFilter != FILTER_ALL && langs.get(i) != languageFilter) {
                continue;
            }
            inLanguage++;
            if (!query.isEmpty()) {
                boolean hit = lower.get(i).contains(queryLower)
                        || (!queryKey.isEmpty() && keys.get(i).contains(queryKey));
                if (!hit) {
                    continue;
                }
            }
            shown.add(i);
        }
        sort(shown);
        adapter.set(shown);

        if (!words.isEmpty() || countView.getText().toString().equals(LOADING)) {
            String language = languageFilter == LANG_AR ? "Arabic "
                    : languageFilter == LANG_EN ? "English " : "";
            if (query.isEmpty()) {
                String order = sortMode == SORT_NEWEST ? "newest first"
                        : sortMode == SORT_AZ ? "A-Z" : "most used first";
                countView.setText(shown.size() + " " + language + "learned words, " + order);
            } else {
                countView.setText(shown.size() + " of " + inLanguage + " " + language + "words");
            }
        }
    }

    /** Orders the indexes. The stored order is already most used first. */
    private void sort(List<Integer> shown) {
        if (sortMode == SORT_NEWEST) {
            Collections.sort(shown, (a, b) -> {
                int c = Long.compare(firsts.get(b), firsts.get(a));
                return c != 0 ? c : Integer.compare(a, b);
            });
        } else if (sortMode == SORT_AZ) {
            final Collator arabic = Collator.getInstance(Locale.forLanguageTag("ar"));
            final Collator latin = Collator.getInstance(Locale.ENGLISH);
            Collections.sort(shown, (a, b) -> {
                boolean arA = langs.get(a) == LANG_AR;
                boolean arB = langs.get(b) == LANG_AR;
                int c;
                if (arA != arB) {
                    c = arA ? -1 : 1; // Arabic words first, then the rest
                } else if (arA) {
                    c = arabic.compare(keys.get(a), keys.get(b));
                } else {
                    c = latin.compare(lower.get(a), lower.get(b));
                }
                return c != 0 ? c : Integer.compare(a, b);
            });
        }
    }

    /** One small card: the word, and below it how many times it was used. */
    private static final class Cell {
        final TextView word;
        final TextView times;

        Cell(TextView word, TextView times) {
            this.word = word;
            this.times = times;
        }
    }

    private final class WordAdapter extends BaseAdapter {
        private List<Integer> items = new ArrayList<>();

        void set(List<Integer> list) {
            items = list;
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return words.get(items.get(position));
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Cell cell;
            View card;
            if (convertView != null && convertView.getTag() instanceof Cell) {
                card = convertView;
                cell = (Cell) convertView.getTag();
            } else {
                LinearLayout box = new LinearLayout(LearnedWordsListActivity.this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setGravity(Gravity.CENTER);
                box.setPadding(ui.dp(6), ui.dp(12), ui.dp(6), ui.dp(12));
                box.setBackground(ui.shape(ui.card, ui.dp(16)));

                TextView word = ui.text("", 16, ui.textPrimary);
                word.setGravity(Gravity.CENTER);
                word.setMaxLines(2);
                word.setEllipsize(TextUtils.TruncateAt.END);
                word.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
                box.addView(word, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                TextView times = ui.text("", 12, ui.textSecondary);
                times.setGravity(Gravity.CENTER);
                times.setSingleLine(true);
                LinearLayout.LayoutParams timesParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                timesParams.topMargin = ui.dp(2);
                box.addView(times, timesParams);

                cell = new Cell(word, times);
                box.setTag(cell);
                card = box;
            }
            int index = items.get(position);
            cell.word.setText(words.get(index));
            cell.times.setText("\u00D7" + counts.get(index));
            return card;
        }
    }
}
