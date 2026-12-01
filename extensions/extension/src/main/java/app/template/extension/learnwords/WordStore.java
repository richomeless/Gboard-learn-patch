package app.template.extension.learnwords;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Learned words: kept in memory for instant lookups while typing, written behind to a private
 * SQLite file on a background thread. Everything stays on the phone.
 */
final class WordStore {
    /** A word is suggested only after it has been typed this many times. */
    static final int MIN_COUNT = 2;
    private static final int MAX_WORDS = 20000;
    private static final String DB_NAME = "learned_words.db";

    private final Object lock = new Object();
    private final WordIndex index = new WordIndex(MAX_WORDS);
    private ExecutorService io;
    private SQLiteDatabase db;
    private boolean opening;
    private volatile boolean ready;

    /** Loads the saved words in the background. Safe to call often; retries after a failure. */
    void open(final Context context) {
        synchronized (lock) {
            if (ready || opening) {
                return;
            }
            opening = true;
            if (io == null) {
                io = Executors.newSingleThreadExecutor(r -> {
                    Thread thread = new Thread(r, "learnwords-io");
                    thread.setDaemon(true);
                    return thread;
                });
            }
        }
        io.execute(() -> {
            try {
                SQLiteDatabase opened = new Helper(context).getWritableDatabase();
                List<WordIndex.Entry> rows = readAll(opened);
                synchronized (lock) {
                    db = opened;
                    for (WordIndex.Entry row : rows) {
                        index.load(row);
                    }
                    ready = true;
                }
            } catch (Throwable ignored) {
                // Storage not available (for example before first unlock): try again next time.
            } finally {
                synchronized (lock) {
                    opening = false;
                }
            }
        });
    }

    void learn(String word, long now) {
        if (!ready) {
            return;
        }
        final WordIndex.Entry snapshot;
        final List<String> evicted = new ArrayList<>();
        synchronized (lock) {
            snapshot = index.learn(word, now, evicted).copy();
        }
        io.execute(() -> {
            try {
                SQLiteDatabase target;
                synchronized (lock) {
                    target = db;
                }
                if (target == null) {
                    return;
                }
                ContentValues values = new ContentValues();
                values.put("k", snapshot.key);
                values.put("disp", snapshot.display);
                values.put("cnt", snapshot.count);
                values.put("ts", snapshot.last);
                target.insertWithOnConflict("words", null, values, SQLiteDatabase.CONFLICT_REPLACE);
                for (String key : evicted) {
                    target.delete("words", "k = ?", new String[] {key});
                }
            } catch (Throwable ignored) {
                // A failed write only loses one count.
            }
        });
    }

    /** Display forms of the best matches for what is typed so far. */
    List<String> suggest(String typedPrefix, int limit) {
        List<String> out = new ArrayList<>();
        if (!ready) {
            return out;
        }
        String prefixKey = WordText.key(typedPrefix);
        synchronized (lock) {
            for (WordIndex.Entry entry
                    : index.suggest(prefixKey, limit, MIN_COUNT, System.currentTimeMillis())) {
                out.add(entry.display);
            }
        }
        return out;
    }

    private static List<WordIndex.Entry> readAll(SQLiteDatabase database) {
        List<WordIndex.Entry> rows = new ArrayList<>();
        Cursor cursor = database.rawQuery("SELECT k, disp, cnt, ts FROM words", null);
        try {
            while (cursor.moveToNext()) {
                rows.add(new WordIndex.Entry(cursor.getString(0), cursor.getString(1),
                        cursor.getInt(2), cursor.getLong(3)));
            }
        } finally {
            cursor.close();
        }
        return rows;
    }

    private static final class Helper extends SQLiteOpenHelper {
        Helper(Context context) {
            super(context, DB_NAME, null, 1);
        }

        @Override
        public void onCreate(SQLiteDatabase database) {
            database.execSQL("CREATE TABLE IF NOT EXISTS words ("
                    + "k TEXT PRIMARY KEY, disp TEXT NOT NULL, cnt INTEGER NOT NULL, ts INTEGER NOT NULL)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
        }
    }
}
