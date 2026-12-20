package com.buddyapps.jepubvocab;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class VocabActivity extends Activity {

    // Existing modes keep their saved values; new ascending/reverse modes are
    // appended so older preferences still mean what they did before.
    private static final int SORT_BOOK_FREQ = 0;      // most frequent first
    private static final int SORT_JITEN_FREQ = 1;     // most common in Japanese first
    private static final int SORT_CHRONO = 2;         // first occurrence in book
    private static final int SORT_BOOK_FREQ_ASC = 3;  // least frequent first
    private static final int SORT_JITEN_FREQ_ASC = 4; // rarest first
    private static final int SORT_CHRONO_LAST = 5;    // last occurrence in book
    private static final int SORT_WORD_ASC = 6;       // A -> Z
    private static final int SORT_WORD_DESC = 7;      // Z -> A

    private static final int[] BOOK_MODES = {
            SORT_BOOK_FREQ, SORT_BOOK_FREQ_ASC,
            SORT_JITEN_FREQ, SORT_JITEN_FREQ_ASC,
            SORT_CHRONO, SORT_CHRONO_LAST,
            SORT_WORD_ASC, SORT_WORD_DESC
    };
    private static final String[] BOOK_LABELS = {
            "Book freq: high → low", "Book freq: low → high",
            "Jiten rank: common → rare", "Jiten rank: rare → common",
            "First in book", "Last in book",
            "Word A → Z", "Word Z → A"
    };
    private static final int[] ALL_MODES = {
            SORT_BOOK_FREQ, SORT_BOOK_FREQ_ASC,
            SORT_JITEN_FREQ, SORT_JITEN_FREQ_ASC,
            SORT_WORD_ASC, SORT_WORD_DESC
    };
    private static final String[] ALL_LABELS = {
            "Book freq: high → low", "Book freq: low → high",
            "Jiten rank: common → rare", "Jiten rank: rare → common",
            "Word A → Z", "Word Z → A"
    };

    private final ArrayList<Library.VocabEntry> entries =
            new ArrayList<Library.VocabEntry>(); // filtered rows shown in the list
    private ArrayList<Library.VocabEntry> allEntries =
            new ArrayList<Library.VocabEntry>(); // complete, sorted word list
    private ArrayAdapter<Library.VocabEntry> adapter;
    private TextView countLabel;
    private EditText search;
    private Button sortButton;
    private Button filterButton;
    private TextView filterSummary;
    private int stateMask;
    private boolean stateExclude;
    // UI-thread cache. Background filter runs get a snapshot and commit their
    // resolved states back only when their filterGeneration is still current.
    private final HashMap<String, Integer> stateCache = new HashMap<String, Integer>();
    private int filterGeneration;
    private boolean oneBook;
    private Library.BookInfo book;
    private int sortMode;
    private int sortGeneration;
    private ArrayList<Library.VocabEntry> chronoCache;

    private static final class Row {
        TextView word;
        TextView snippet;
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Ui.applyWindowStyle(this);
        int bookIndex = getIntent().getIntExtra("book", -1);
        oneBook = bookIndex >= 0 && bookIndex < Library.books.size();
        if (oneBook) Library.ensureBookLoaded(this, bookIndex);
        book = oneBook ? Library.books.get(bookIndex) : null;
        sortMode = getSharedPreferences("mokuroku", MODE_PRIVATE)
                .getInt("vocabSort", SORT_BOOK_FREQ);
        stateMask = getSharedPreferences("mokuroku", MODE_PRIVATE)
                .getInt("vocab_state_mask", 0) & 7;
        stateExclude = getSharedPreferences("mokuroku", MODE_PRIVATE)
                .getBoolean("vocab_state_exclude", false) && stateMask != 0;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.bg(this));
        root.addView(Ui.topBar(this, oneBook ? book.title : "All vocabulary", true));

        EditText[] searchRef = new EditText[1];
        LinearLayout searchBar = Ui.searchBar(this, "Search words", searchRef);
        search = searchRef[0];
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sblp.setMargins(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 6));
        final Runnable searchDebounce = new Runnable() {
            @Override public void run() { applyFilter(); }
        };
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                search.removeCallbacks(searchDebounce);
                search.postDelayed(searchDebounce, 150);
            }
        });
        root.addView(searchBar, sblp);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(android.view.Gravity.CENTER_VERTICAL);
        top.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), Ui.dp(this, 4));
        countLabel = Ui.label(this, "", 12, Ui.secondary(this), false);
        countLabel.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sortButton = Ui.tonalButton(this, "", new View.OnClickListener() {
            @Override public void onClick(View v) { chooseSort(); }
        });
        sortButton.setSingleLine(true);
        sortButton.setEllipsize(android.text.TextUtils.TruncateAt.END);
        updateSortButton();
        top.addView(countLabel);
        top.addView(sortButton);
        root.addView(top);

        LinearLayout filterRow = new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        filterRow.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), Ui.dp(this, 6));
        filterButton = Ui.tonalButton(this, "Filter", new View.OnClickListener() {
            @Override public void onClick(View v) { chooseStateFilter(); }
        });
        filterButton.setSingleLine(true);
        filterSummary = Ui.label(this, "", 12, Ui.secondary(this), false);
        filterSummary.setPadding(Ui.dp(this, 8), 0, 0, 0);
        filterRow.addView(filterButton);
        filterRow.addView(filterSummary, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(filterRow);
        updateFilterUi();

        ListView list = new ListView(this);
        list.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        list.setDivider(null);
        list.setDividerHeight(Ui.dp(this, 8));
        list.setPadding(Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 16));
        list.setClipToPadding(false);
        adapter = new ArrayAdapter<Library.VocabEntry>(this,
                android.R.layout.simple_list_item_1, entries) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                Library.VocabEntry v = getItem(position);
                LinearLayout row;
                Row holder;
                if (convertView instanceof LinearLayout
                        && convertView.getTag() instanceof Row) {
                    row = (LinearLayout) convertView;
                    holder = (Row) row.getTag();
                } else {
                    row = new LinearLayout(VocabActivity.this);
                    row.setOrientation(LinearLayout.VERTICAL);
                    row.setPadding(Ui.dp(VocabActivity.this, 12), Ui.dp(VocabActivity.this, 10),
                            Ui.dp(VocabActivity.this, 12), Ui.dp(VocabActivity.this, 10));
                    row.setBackground(Ui.rippleSurface(VocabActivity.this,
                            Ui.surfaceContainer(VocabActivity.this), 14, true));
                    holder = new Row();
                    holder.word = Ui.label(VocabActivity.this, "",
                            16, Ui.primary(VocabActivity.this), true);
                    holder.snippet = Ui.label(VocabActivity.this, "",
                            12, Ui.faint(VocabActivity.this), false);
                    row.addView(holder.word);
                    row.addView(holder.snippet);
                    row.setTag(holder);
                }
                int st = KnownWords.state(VocabActivity.this, v.word);
                String mark = st == KnownWords.MATURE ? "  [mature]" : st == KnownWords.YOUNG ? "  [young]" : "";
                holder.word.setText(v.word + "    ×" + Ui.num(v.count) + mark);
                if (st == KnownWords.MATURE) holder.word.setTextColor(Ui.green(VocabActivity.this));
                else if (st == KnownWords.YOUNG) holder.word.setTextColor(Ui.blue(VocabActivity.this));
                else holder.word.setTextColor(Ui.primary(VocabActivity.this));
                if (v.snippet == null || v.snippet.isEmpty()) {
                    holder.snippet.setVisibility(View.GONE);
                } else {
                    holder.snippet.setText(v.snippet);
                    holder.snippet.setVisibility(View.VISIBLE);
                }
                return row;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                final Library.VocabEntry entry = entries.get(pos);
                Ui.wordDialog(VocabActivity.this, entry.word, entry.snippet, new Runnable() {
                    @Override public void run() {
                        stateCache.clear();
                        if (stateMask != 0) applyFilter();
                        else if (adapter != null) adapter.notifyDataSetChanged();
                    }
                });
            }
        });
        root.addView(list);
        Ui.applySystemBarInsets(root);
        setContentView(root);

        if (oneBook) {
            setTitle("Vocabulary · " + book.title);
            setAllEntries(book.vocab);
            applySort();
        } else {
            setTitle("Vocabulary · all books");
            countLabel.setText("Building vocabulary…");
            if (sortMode == SORT_CHRONO || sortMode == SORT_CHRONO_LAST) {
                sortMode = SORT_BOOK_FREQ;
                updateSortButton();
            }
            new Thread(new Runnable() {
                @Override public void run() {
                    final List<Library.VocabEntry> all;
                    try {
                        all = Library.allVocabulary(VocabActivity.this);
                    } catch (Throwable e) {
                        return;
                    }
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (isFinishing()) return;
                            setAllEntries(all);
                            applySort();
                        }
                    });
                }
            }).start();
        }
    }

    private static int positionOf(int[] modes, int mode) {
        for (int i = 0; i < modes.length; i++) {
            if (modes[i] == mode) return i;
        }
        return 0;
    }

    private void chooseSort() {
        final int[] modes = oneBook ? BOOK_MODES : ALL_MODES;
        final String[] labels = oneBook ? BOOK_LABELS : ALL_LABELS;
        int selected = positionOf(modes, sortMode);
        Ui.showChoiceDialog(this, "Sort vocabulary", labels, selected,
                new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface d, int which) {
                int chosen = modes[which];
                d.dismiss();
                if (chosen == sortMode) return;
                sortMode = chosen;
                getSharedPreferences("mokuroku", MODE_PRIVATE).edit()
                        .putInt("vocabSort", sortMode).apply();
                updateSortButton();
                applySort();
            }
        });
    }

    private void updateSortButton() {
        if (sortButton == null) return;
        final int[] modes = oneBook ? BOOK_MODES : ALL_MODES;
        final String[] labels = oneBook ? BOOK_LABELS : ALL_LABELS;
        int pos = positionOf(modes, sortMode);
        if (pos < 0 || pos >= labels.length) pos = 0;
        sortButton.setText(labels[pos]);
        sortButton.setContentDescription("Sort: " + labels[pos]);
    }

    /** Keeps the full list; the adapter shows only rows matching the search. */
    private void setAllEntries(List<Library.VocabEntry> list) {
        allEntries = new ArrayList<Library.VocabEntry>(list);
        applyFilter();
    }

    private void chooseStateFilter() {
        Ui.showStateFilterDialog(this, stateMask, stateExclude,
                new Ui.StateFilterCallback() {
            @Override public void onFilter(int mask, boolean exclude) {
                stateMask = mask & 7;
                stateExclude = stateMask != 0 && exclude;
                getSharedPreferences("mokuroku", MODE_PRIVATE).edit()
                        .putInt("vocab_state_mask", stateMask)
                        .putBoolean("vocab_state_exclude", stateExclude).apply();
                updateFilterUi();
                applyFilter();
            }
        });
    }

    private void updateFilterUi() {
        if (filterButton == null) return;
        if (stateMask == 0) {
            filterButton.setText("Filter");
            filterButton.setTextColor(Ui.onSecondaryContainer(this));
            filterButton.setBackground(Ui.rippleSurface(this,
                    Ui.secondaryContainer(this), 20, false));
            filterSummary.setText("All word states");
        } else {
            filterButton.setText("Filter · " + Integer.bitCount(stateMask));
            filterButton.setTextColor(Ui.onPrimaryContainer(this));
            filterButton.setBackground(Ui.rippleSurface(this,
                    Ui.primaryContainer(this), 20, false));
            filterSummary.setText(describeStateFilter());
        }
        filterButton.setContentDescription("Filter word states: " + describeStateFilter());
    }

    private String describeStateFilter() {
        if (stateMask == 0) return "All word states";
        String[] names = {"Unknown", "Young", "Mature"};
        StringBuilder sb = new StringBuilder(stateExclude ? "Exclude: " : "Include: ");
        boolean first = true;
        for (int i = 0; i < names.length; i++) {
            if ((stateMask & (1 << i)) == 0) continue;
            if (!first) sb.append(", ");
            sb.append(names[i]);
            first = false;
        }
        return sb.toString();
    }

    private int stateOf(Map<String, Integer> known, Map<String, Integer> cache, String word) {
        String w = KnownWords.normalize(word);
        Integer cached = cache.get(w);
        if (cached != null) return cached;
        int st = KnownWords.stateFromMap(known, w);
        cache.put(w, st);
        return st;
    }

    private void applyFilter() {
        final int generation = ++filterGeneration;
        final String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        final boolean hasQuery = !query.isEmpty();

        if (stateMask == 0) {
            entries.clear();
            for (Library.VocabEntry e : allEntries) {
                if (hasQuery
                        && (e.word == null || !e.word.toLowerCase(Locale.ROOT).contains(query))) {
                    continue;
                }
                entries.add(e);
            }
            adapter.notifyDataSetChanged();
            updateCount();
            return;
        }

        final int mask = stateMask;
        final boolean exclude = stateExclude;
        final ArrayList<Library.VocabEntry> snapshot =
                new ArrayList<Library.VocabEntry>(allEntries);
        if (!JMDict.isLoaded()) stateCache.clear();
        final HashMap<String, Integer> cacheSnapshot =
                new HashMap<String, Integer>(stateCache);
        countLabel.setText("Filtering…");
        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                KnownWords.ensureLoaded(app);
                if (!JMDict.isLoaded()) JMDict.load(app);
                final Map<String, Integer> known = KnownWords.effectiveMap(app);
                final HashMap<String, Integer> resolved =
                        new HashMap<String, Integer>(cacheSnapshot);
                final ArrayList<Library.VocabEntry> result =
                        new ArrayList<Library.VocabEntry>();
                for (Library.VocabEntry e : snapshot) {
                    if (hasQuery
                            && (e.word == null
                            || !e.word.toLowerCase(Locale.ROOT).contains(query))) {
                        continue;
                    }
                    int st = stateOf(known, resolved, e.word);
                    boolean selected = (mask & (1 << st)) != 0;
                    if (exclude == selected) continue;
                    result.add(e);
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (isFinishing() || generation != filterGeneration) return;
                        stateCache.putAll(resolved);
                        entries.clear();
                        entries.addAll(result);
                        adapter.notifyDataSetChanged();
                        updateCount();
                    }
                });
            }
        }, "vocab-filter").start();
    }

    private void applySort() {
        if (oneBook && (sortMode == SORT_CHRONO || sortMode == SORT_CHRONO_LAST)) {
            final boolean reverse = sortMode == SORT_CHRONO_LAST;
            if (chronoCache == null) {
                countLabel.setText("Building chronological order…");
                final int generation = ++sortGeneration;
                new Thread(new Runnable() {
                    @Override public void run() {
                        final ArrayList<Library.VocabEntry> result =
                                Library.chronologicalVocab(VocabActivity.this, book);
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (isFinishing() || generation != sortGeneration) return;
                                chronoCache = result;
                                setAllEntries(reverse ? reversed(result) : result);
                            }
                        });
                    }
                }).start();
            } else {
                setAllEntries(reverse ? reversed(chronoCache) : chronoCache);
            }
            return;
        }

        final int mode = sortMode;
        final int generation = ++sortGeneration;
        final ArrayList<Library.VocabEntry> sorted = new ArrayList<Library.VocabEntry>(allEntries);
        if ((mode == SORT_JITEN_FREQ || mode == SORT_JITEN_FREQ_ASC) && !JMDict.isLoaded()) {
            countLabel.setText("Loading Jiten ranks…");
        } else {
            countLabel.setText("Sorting…");
        }
        new Thread(new Runnable() {
            @Override public void run() {
                final java.util.HashMap<String, Integer> rankMap;
                if (mode == SORT_JITEN_FREQ || mode == SORT_JITEN_FREQ_ASC) {
                    if (!JMDict.isLoaded()) JitenRank.load(getApplicationContext());
                    rankMap = new java.util.HashMap<String, Integer>(sorted.size() * 2);
                    for (int i = 0; i < sorted.size(); i++) {
                        String w = sorted.get(i).word;
                        if (w == null) w = "";
                        if (!rankMap.containsKey(w)) {
                            rankMap.put(w, JitenRank.rank(w));
                        }
                    }
                } else {
                    rankMap = null;
                }
                Collections.sort(sorted, new Comparator<Library.VocabEntry>() {
                    @Override public int compare(Library.VocabEntry a, Library.VocabEntry b) {
                        String wa = a.word == null ? "" : a.word;
                        String wb = b.word == null ? "" : b.word;
                        if (mode == SORT_BOOK_FREQ || mode == SORT_BOOK_FREQ_ASC) {
                            int c = mode == SORT_BOOK_FREQ
                                    ? Integer.compare(b.count, a.count)
                                    : Integer.compare(a.count, b.count);
                            if (c != 0) return c;
                            return wa.compareTo(wb);
                        }
                        if (mode == SORT_JITEN_FREQ || mode == SORT_JITEN_FREQ_ASC) {
                            int ra = rankMap.get(wa);
                            int rb = rankMap.get(wb);
                            int c = mode == SORT_JITEN_FREQ
                                    ? Integer.compare(ra, rb) : Integer.compare(rb, ra);
                            if (c != 0) return c;
                            return wa.compareTo(wb);
                        }
                        return mode == SORT_WORD_ASC ? wa.compareTo(wb) : wb.compareTo(wa);
                    }
                });
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (isFinishing() || generation != sortGeneration) return;
                        setAllEntries(sorted);
                    }
                });
            }
        }).start();
    }

    private static List<Library.VocabEntry> reversed(List<Library.VocabEntry> list) {
        ArrayList<Library.VocabEntry> out = new ArrayList<Library.VocabEntry>(list);
        Collections.reverse(out);
        return out;
    }

    private void updateCount() {
        boolean filtered = stateMask != 0 || !search.getText().toString().trim().isEmpty();
        String shown = filtered
                ? Ui.num(entries.size()) + " of " + Ui.num(allEntries.size())
                : Ui.num(entries.size());
        countLabel.setText(shown + " words  ·  Tap for meaning");
    }
}
