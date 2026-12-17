package com.buddyapps.jepubvocab;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final int PICK_EPUBS = 42;
    private static final int REQ_EXPORT = 43;
    private static final int REQ_IMPORT = 44;
    private static final String[] VIEW_NAMES = {"Card", "List", "Grid"};
    private static final String[] SORT_NAMES = {
            "Name", "Time added", "Characters", "Words", "Dialogue", "Avg sentence length",
            "Coverage (occ)", "Coverage (words)", "Readable %", "i+1 sentences"};

    private SharedPreferences prefs;
    private int viewMode;
    private int sortMode;
    private boolean sortDescending;
    private TextView info;
    private EditText search;
    private ImageButton viewButton;
    private ImageButton sortButton;
    private ImageButton orderButton;
    private ListView list;
    private GridView grid;
    private FrameLayout holder;
    private ImageButton addFab;
    private TextView emptyView;
    private ArrayAdapter<Library.BookInfo> listAdapter;
    private ArrayAdapter<Library.BookInfo> gridAdapter;
    private final ArrayList<Library.BookInfo> displayed = new ArrayList<Library.BookInfo>();
    private LinearLayout libraryView;
    private View storageView;
    private LinearLayout storageList;
    private TextView storageSummary;
    private Button libraryTab;
    private Button storageTab;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyWindowStyle(this);
        setTitle("Mokuroku");
        prefs = getSharedPreferences("mokuroku", MODE_PRIVATE);
        viewMode = prefs.getInt("view", Ui.MODE_LIST);
        sortMode = prefs.getInt("sort", 0);
        sortDescending = prefs.getBoolean("desc", sortMode != 0);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.bg(this));

        libraryView = new LinearLayout(this);
        libraryView.setOrientation(LinearLayout.VERTICAL);

        viewButton = iconButton(R.drawable.ic_view_list, "View", new View.OnClickListener() {
            @Override public void onClick(View v) { chooseView(); }
        });
        sortButton = iconButton(R.drawable.ic_sort, "Sort", new View.OnClickListener() {
            @Override public void onClick(View v) { chooseSort(); }
        });
        orderButton = iconButton(R.drawable.ic_down, "Sort descending",
                new View.OnClickListener() {
            @Override public void onClick(View v) {
                sortDescending = !sortDescending;
                prefs.edit().putBoolean("desc", sortDescending).apply();
                updateButtons();
                refresh();
            }
        });
        ImageButton vocabBtn = iconButton(R.drawable.ic_vocab, "Vocabulary", new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, VocabActivity.class));
            }
        });
        ImageButton reloadBtn = iconButton(R.drawable.ic_reload, "Reload", new View.OnClickListener() {
            @Override public void onClick(View v) { rebuild(); }
        });
        LinearLayout topActions = new LinearLayout(this);
        topActions.setOrientation(LinearLayout.HORIZONTAL);
        topActions.setGravity(Gravity.CENTER_VERTICAL);
        topActions.setPadding(dp(12), dp(6), dp(12), dp(2));
        topActions.addView(viewButton);
        topActions.addView(sortButton);
        topActions.addView(orderButton);
        topActions.addView(vocabBtn);
        topActions.addView(reloadBtn);
        libraryView.addView(topActions);

        EditText[] searchRef = new EditText[1];
        LinearLayout searchBar = Ui.searchBar(this, "Search title", searchRef);
        search = searchRef[0];
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sblp.setMargins(dp(16), dp(4), dp(16), dp(6));
        libraryView.addView(searchBar, sblp);

        info = Ui.label(this, "", 12, Ui.secondary(this), false);
        info.setPadding(dp(16), 0, dp(16), dp(6));
        libraryView.addView(info);

        holder = new FrameLayout(this);
        holder.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(dp(8));
        list.setPadding(dp(12), dp(4), dp(12), dp(88));
        list.setClipToPadding(false);
        grid = new GridView(this);
        grid.setNumColumns(2);
        grid.setHorizontalSpacing(dp(12));
        grid.setVerticalSpacing(dp(12));
        grid.setPadding(dp(12), dp(4), dp(12), dp(88));
        grid.setClipToPadding(false);
        grid.setGravity(Gravity.CENTER);
        holder.addView(list);
        holder.addView(grid);
        addFab = Ui.fab(this, R.drawable.ic_add, "Add EPUBs", new View.OnClickListener() {
            @Override public void onClick(View v) { pick(); }
        });
        holder.addView(addFab);

        emptyView = Ui.label(this,
                "No books match. Add EPUBs or clear your search.", 14, Ui.faint(this), false);
        emptyView.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
        emptyView.setLayoutParams(elp);
        list.setEmptyView(emptyView);
        grid.setEmptyView(emptyView);
        libraryView.addView(holder);

        storageView = buildStorageView();
        root.addView(libraryView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(storageView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(Ui.bottomNav(this,
                new String[]{"Library", "Storage"},
                new int[]{R.drawable.ic_view_list, R.drawable.ic_notes},
                0,
                new Ui.OnTabListener() {
                    @Override public void onTab(int index) { showTab(index == 0); }
                }));

        setContentView(root);
        showTab(true);

        listAdapter = new ArrayAdapter<Library.BookInfo>(this,
                android.R.layout.simple_list_item_1, displayed) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                return Ui.bookView(MainActivity.this, getItem(position), null, viewMode);
            }
        };
        gridAdapter = new ArrayAdapter<Library.BookInfo>(this,
                android.R.layout.simple_list_item_1, displayed) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                return Ui.bookView(MainActivity.this, getItem(position), null, Ui.MODE_GRID);
            }
        };
        list.setAdapter(listAdapter);
        grid.setAdapter(gridAdapter);

        AdapterView.OnItemClickListener click = new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View v,
                                             int position, long id) {
                Library.BookInfo book = (Library.BookInfo) parent.getItemAtPosition(position);
                Ui.openBook(MainActivity.this, book.index);
            }
        };
        list.setOnItemClickListener(click);
        grid.setOnItemClickListener(click);

        final Runnable searchDebounce = new Runnable() {
            @Override public void run() { refresh(); }
        };
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                search.removeCallbacks(searchDebounce);
                search.postDelayed(searchDebounce, 150);
            }
        });

        updateButtons();
        switchViews();
        info.setText("Loading library…");

        // Parsing many EPUBs can take seconds. Do it off the main thread so the
        // app never appears frozen on its launch screen.
        final ProgressDialog loading = ProgressDialog.show(this, "Mokuroku",
                "Loading library…", true, false);
        new Thread(new Runnable() {
            @Override public void run() {
                final Throwable[] failure = new Throwable[1];
                try {
                    Library.load(MainActivity.this);
                } catch (Throwable e) {
                    failure[0] = e;
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        loading.dismiss();
                        refresh();
                        if (failure[0] != null) {
                            Toast.makeText(MainActivity.this,
                                    "Could not load library: " + failure[0].getMessage(),
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }).start();
    }

    private int dp(int value) { return Ui.dp(this, value); }

    // ------------------------------------------------------------- bottom tabs

    private View buildTabs() {
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        View top = new View(this);
        top.setBackgroundColor(Ui.dividerColor(this));
        top.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1));

        libraryTab = tabButton("Library", R.drawable.ic_view_list, new View.OnClickListener() {
            @Override public void onClick(View v) { showTab(true); }
        });
        storageTab = tabButton("Storage", R.drawable.ic_delete, new View.OnClickListener() {
            @Override public void onClick(View v) { showTab(false); }
        });
        libraryTab.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        storageTab.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tabs.addView(libraryTab);
        tabs.addView(storageTab);
        // The divider is drawn by the top of this bar, not by tab buttons.
        LinearLayout wrapper = new LinearLayout(this);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.addView(top);
        wrapper.addView(tabs, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrapper;
    }

    private Button tabButton(String label, int icon, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(12);
        b.setAllCaps(false);
        b.setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setOnClickListener(listener);
        return b;
    }

    private void showTab(boolean library) {
        libraryView.setVisibility(library ? View.VISIBLE : View.GONE);
        storageView.setVisibility(library ? View.GONE : View.VISIBLE);
        if (!library) refreshStorage();
    }

    // ----------------------------------------------------------------- storage

    private View buildStorageView() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(12), dp(16), dp(16));

        box.addView(Ui.label(this, "Storage", 20, Ui.primary(this), true));
        storageSummary = Ui.label(this, "", 12, Ui.secondary(this), false);
        storageSummary.setBackground(Ui.roundedShape(this, Ui.surfaceContainer(this), 14, true));
        storageSummary.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams sslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sslp.setMargins(0, dp(8), 0, dp(10));
        box.addView(storageSummary, sslp);

        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMargins(0, dp(4), 0, dp(4));
        box.addView(Ui.tonalButton(this, "Export backup…", new View.OnClickListener() {
            @Override public void onClick(View v) { exportBackup(); }
        }), blp);
        box.addView(Ui.tonalButton(this, "Import backup…", new View.OnClickListener() {
            @Override public void onClick(View v) { confirmImportBackup(); }
        }), blp);
        box.addView(Ui.tonalButton(this, "Configure Anki coverage…", new View.OnClickListener() {
            @Override public void onClick(View v) { configureAnki(); }
        }), blp);
        box.addView(Ui.tonalButton(this, "Sync Anki coverage", new View.OnClickListener() {
            @Override public void onClick(View v) { syncAnki(); }
        }), blp);
        box.addView(Ui.outlinedButton(this, "Delete all computed data",
                new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmDelete("Delete all computed data?",
                        "Every parsed book will be removed. Copied EPUBs are kept.",
                        new Runnable() {
                    @Override public void run() {
                        Library.clearComputed(MainActivity.this);
                        refresh();
                        Toast.makeText(MainActivity.this, "Computed data deleted",
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }), blp);
        box.addView(Ui.outlinedButton(this, "Delete all copied EPUBs",
                new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmDelete("Delete all copied EPUBs?",
                        "Only old EPUB copies inside the app are removed. "
                                + "Computed books stay available.",
                        new Runnable() {
                    @Override public void run() {
                        int n = Library.deleteAllEpubs(MainActivity.this);
                        refreshStorage();
                        Toast.makeText(MainActivity.this,
                                "Deleted " + Ui.num(n) + " EPUB copy/copies",
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }));
        box.addView(Ui.label(this,
                "New imports keep only extracted text, word data and a small cover. "
                        + "The original EPUB is never stored. Backup includes your parsed library "
                        + "and app settings; use it to move data before installing a local build.",
                12, Ui.faint(this), false));

        storageList = new LinearLayout(this);
        storageList.setOrientation(LinearLayout.VERTICAL);
        box.addView(storageList);
        scroll.addView(box);
        return scroll;
    }

    private Button smallButton(String label, View.OnClickListener listener) {
        Button b = Ui.outlinedButton(this, label, listener);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(3), 0, dp(3));
        b.setLayoutParams(lp);
        return b;
    }

    private void confirmDelete(String title, String message, final Runnable action) {
        Ui.confirmDialog(this, title, message, "Delete", action);
    }

    private java.util.concurrent.atomic.AtomicInteger coverageWorkerId =
            new java.util.concurrent.atomic.AtomicInteger();

    private void loadCoverageAsync() {
        final ArrayList<Library.BookInfo> snapshot = new ArrayList<Library.BookInfo>(displayed);
        boolean missing = false;
        for (Library.BookInfo b : snapshot) {
            if (b.coverage == null) { missing = true; break; }
        }
        if (!missing) return;
        final int workerId = coverageWorkerId.incrementAndGet();
        final int generation = Library.coverageGeneration();
        final Context app = getApplicationContext();
        final int sortAtStart = sortMode;
        new Thread(new Runnable() {
            @Override public void run() {
                KnownWords.ensureLoaded(app);
                final java.util.Map<String, Integer> known = KnownWords.effectiveMap(app);
                if (known.isEmpty()) return;
                final java.util.concurrent.atomic.AtomicInteger changed = new java.util.concurrent.atomic.AtomicInteger();
                final java.util.concurrent.atomic.AtomicInteger done = new java.util.concurrent.atomic.AtomicInteger();
                int workers = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors()));
                workers = Math.min(workers, snapshot.size());
                final java.util.concurrent.atomic.AtomicInteger next = new java.util.concurrent.atomic.AtomicInteger();
                Thread[] threads = new Thread[workers];
                for (int t = 0; t < workers; t++) {
                    threads[t] = new Thread(new Runnable() {
                        @Override public void run() {
                            while (true) {
                                if (isFinishing()) return;
                                if (workerId != coverageWorkerId.get()) return;
                                if (generation != Library.coverageGeneration()) return;
                                int i = next.getAndIncrement();
                                if (i >= snapshot.size()) return;
                                Library.BookInfo b = snapshot.get(i);
                                if (b.coverage == null) {
                                    try {
                                        Library.computeAndCacheCoverage(app, b, known, generation);
                                        changed.incrementAndGet();
                                    } catch (Throwable ignored) { }
                                }
                                int finished = done.incrementAndGet();
                                if (finished % 3 == 0 || finished == snapshot.size()) {
                                    final int p = finished;
                                    runOnUiThread(new Runnable() {
                                        @Override public void run() {
                                            if (isFinishing() || info == null) return;
                                            if (workerId != coverageWorkerId.get()) return;
                                            if (sortMode >= 6) info.setText("Computing coverage… " + p + " / " + snapshot.size());
                                        }
                                    });
                                }
                            }
                        }
                    }, "coverage-" + t);
                    threads[t].start();
                }
                for (Thread t : threads) {
                    try { t.join(); } catch (InterruptedException ignored) { }
                }
                final boolean any = changed.get() > 0;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (isFinishing()) return;
                        if (workerId != coverageWorkerId.get()) return;
                        if (any && sortMode >= 6 && sortMode == sortAtStart) refresh();
                        else if (any) {
                            if (listAdapter != null) listAdapter.notifyDataSetChanged();
                            if (gridAdapter != null) gridAdapter.notifyDataSetChanged();
                        } else if (sortMode >= 6) {
                            refresh();
                        }
                    }
                });
            }
        }, "coverage-main").start();
    }

    private void refreshStorage() {
        if (storageSummary == null || storageList == null) return;
        File dir = Library.booksDir(this);
        File[] files = dir.listFiles();
        long epubBytes = 0;
        int epubCount = 0;
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.getName().toLowerCase().endsWith(".epub")) {
                    epubBytes += f.length();
                    epubCount++;
                }
            }
        }
        int[] knownCounts = KnownWords.counts(this);
        storageSummary.setText(Ui.num(Library.computedCount(this)) + " parsed books  ·  "
                + Ui.size(Library.computedBytes(this)) + " computed  ·  "
                + Ui.num(epubCount) + " copied EPUBs, " + Ui.size(epubBytes)
                + "  ·  database " + Ui.size(Library.databaseBytes(this))
                + "\nAnki known words: " + Ui.num(knownCounts[0] + knownCounts[1])
                + " (" + Ui.num(knownCounts[0]) + " mature · " + Ui.num(knownCounts[1])
                + " young)  ·  manual " + Ui.num(knownCounts[2]));

        storageList.removeAllViews();
        HashSet<String> shown = new HashSet<String>();
        for (Library.BookInfo book : Library.books) {
            shown.add(book.fileName);
            addStorageCard(storageRow(book));
        }
        if (files != null) {
            Arrays.sort(files, new Comparator<File>() {
                @Override public int compare(File a, File b) {
                    return a.getName().compareToIgnoreCase(b.getName());
                }
            });
            for (File f : files) {
                if (!f.isFile() || !f.getName().toLowerCase().endsWith(".epub")) continue;
                if (shown.contains(f.getName())) continue;
                addStorageCard(epubRow(f));
            }
        }
    }

    private void addStorageCard(View card) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        storageList.addView(card, lp);
    }

    private View storageRow(final Library.BookInfo book) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        row.setBackground(Ui.rippleSurface(this, Ui.surfaceContainer(this), 14, true));
        row.addView(Ui.label(this, book.title, 14, Ui.primary(this), true));

        File copy = new File(Library.booksDir(this), book.fileName);
        String detail = book.fileName + "  ·  "
                + Ui.size(Library.bookBytes(this, book.fileName)) + " computed";
        if (copy.isFile()) detail += "  ·  " + Ui.size(copy.length()) + " EPUB copy";
        row.addView(Ui.label(this, detail, 11, Ui.secondary(this), false));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(4), 0, 0);
        Button deleteData = smallButton("Delete data", new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmDelete("Delete computed data?",
                        "Remove the parsed text, vocabulary and cover for “"
                                + book.title + "”?",
                        new Runnable() {
                    @Override public void run() {
                        Library.deleteComputed(MainActivity.this, book);
                        refresh();
                        Toast.makeText(MainActivity.this, "Computed data deleted",
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dlp.setMargins(0, dp(2), dp(4), dp(2));
        actions.addView(deleteData, dlp);
        if (copy.isFile()) {
            Button deleteEpub = smallButton("Delete EPUB", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    deleteEpubFile(book.fileName);
                }
            });
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            elp.setMargins(dp(4), dp(2), 0, dp(2));
            actions.addView(deleteEpub, elp);
        }
        row.addView(actions);
        return row;
    }

    private View epubRow(final File file) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        row.setBackground(Ui.rippleSurface(this, Ui.surfaceContainer(this), 14, true));
        row.addView(Ui.label(this, file.getName(), 14, Ui.primary(this), true));
        row.addView(Ui.label(this, Ui.size(file.length())
                + " copied EPUB  ·  no computed data", 11, Ui.secondary(this), false));
        Button deleteEpub = smallButton("Delete EPUB", new View.OnClickListener() {
            @Override public void onClick(View v) { deleteEpubFile(file.getName()); }
        });
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.topMargin = dp(6);
        row.addView(deleteEpub, elp);
        return row;
    }

    private void deleteEpubFile(final String fileName) {
        confirmDelete("Delete copied EPUB?", "Remove “" + fileName
                + "” from the app's private storage?", new Runnable() {
            @Override public void run() {
                Library.deleteEpub(MainActivity.this, fileName);
                refreshStorage();
                Toast.makeText(MainActivity.this, "EPUB copy deleted",
                        Toast.LENGTH_SHORT).show();
            }
        });
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(Ui.dividerColor(this));
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return v;
    }

    private ImageButton iconButton(int icon, String description,
                                   View.OnClickListener listener) {
        ImageButton b = Ui.iconButton(this, icon, description, listener);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        lp.setMargins(dp(1), dp(4), dp(1), dp(4));
        b.setLayoutParams(lp);
        return b;
    }

    private void describe(ImageButton b, String description) {
        b.setContentDescription(description);
        b.setTooltipText(description);
    }

    private void updateButtons() {
        int viewIcon = viewMode == Ui.MODE_GRID ? R.drawable.ic_view_grid
                : viewMode == Ui.MODE_LIST ? R.drawable.ic_view_list
                : R.drawable.ic_view_card;
        viewButton.setImageResource(viewIcon);
        describe(viewButton, "View: " + VIEW_NAMES[viewMode]);
        describe(sortButton, "Sort: " + SORT_NAMES[sortMode]);
        orderButton.setImageResource(sortDescending ? R.drawable.ic_down : R.drawable.ic_up);
        describe(orderButton, sortDescending ? "Sort descending" : "Sort ascending");
    }

    private void switchViews() {
        // AdapterView forces itself VISIBLE whenever its data changes, so merely
        // setting GONE is not enough. Detach the inactive adapter view instead.
        boolean asGrid = viewMode == Ui.MODE_GRID;
        holder.removeAllViews();
        holder.addView(asGrid ? grid : list);
        holder.addView(emptyView);
        if (addFab != null) {
            holder.addView(addFab);
            addFab.bringToFront();
        }
        list.setEmptyView(emptyView);
        grid.setEmptyView(emptyView);
    }

    private void chooseView() {
        Ui.showChoiceDialog(this, "Display books as", VIEW_NAMES, viewMode,
                new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        viewMode = which;
                        prefs.edit().putInt("view", which).apply();
                        d.dismiss();
                        updateButtons();
                        switchViews();
                        refresh();
                    }
                });
    }

    private void chooseSort() {
        Ui.showChoiceDialog(this, "Sort books by", SORT_NAMES, sortMode,
                new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        sortMode = which;
                        sortDescending = which != 0;
                        prefs.edit().putInt("sort", which)
                                .putBoolean("desc", sortDescending).apply();
                        d.dismiss();
                        updateButtons();
                        refresh();
                    }
                });
    }

    // Ignore whitespace, unify full/half-width characters, and treat hiragana and
    // katakana as the same so "べ" finds a title written as "ベアー".
    private static String normalize(String s) {
        String n = Normalizer.normalize(s, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(n.length());
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            if (Character.isWhitespace(c)) continue;
            if (c >= 0x3041 && c <= 0x3096) c += 0x60; // hiragana -> katakana
            out.append(c);
        }
        return out.toString();
    }

    private static Library.Coverage cov(Library.BookInfo b) {
        return b != null && b.coverage != null ? b.coverage : new Library.Coverage();
    }

    private boolean matches(Library.BookInfo book, String query) {
        String q = normalize(query);
        if (q.isEmpty()) return true;
        String title = normalize(book.title);
        if (title.contains(q)) return true;
        // "くま ベアー" should find a title with other words in between.
        String[] tokens = query.trim().split("\\s+");
        if (tokens.length < 2) return false;
        for (String token : tokens) {
            if (!title.contains(normalize(token))) return false;
        }
        return true;
    }

    private void refresh() {
        String query = search.getText().toString().trim();
        displayed.clear();
        for (Library.BookInfo book : Library.books) {
            if (!query.isEmpty() && !matches(book, query)) continue;
            displayed.add(book);
        }
        final int sort = sortMode;
        Collections.sort(displayed, new Comparator<Library.BookInfo>() {
            @Override public int compare(Library.BookInfo a, Library.BookInfo b) {
                int result;
                if (sort == 1) result = Long.compare(a.addedAt, b.addedAt);
                else if (sort == 2) result = Long.compare(a.charCount, b.charCount);
                else if (sort == 3) result = Integer.compare(a.vocabCount, b.vocabCount);
                else if (sort == 4) result = Double.compare(a.dialoguePercent, b.dialoguePercent);
                else if (sort == 5) result = Double.compare(a.avgSentenceLength, b.avgSentenceLength);
                else if (sort == 6) result = Double.compare(cov(a).totalOccPct(), cov(b).totalOccPct());
                else if (sort == 7) result = Double.compare(cov(a).totalUniPct(), cov(b).totalUniPct());
                else if (sort == 8) result = Double.compare(cov(a).readablePct(), cov(b).readablePct());
                else if (sort == 9) result = Integer.compare(cov(a).i1Sent, cov(b).i1Sent);
                else result = a.title.compareToIgnoreCase(b.title);
                return sortDescending ? -result : result;
            }
        });
        listAdapter.notifyDataSetChanged();
        gridAdapter.notifyDataSetChanged();
        info.setText(Ui.num(Library.books.size()) + " books  ·  "
                + Ui.num(Library.totalVocab()) + " unique words  ·  showing "
                + Ui.num(displayed.size()));
        refreshStorage();
        // Coverage needs the full text of every book, so only build it when
        // the user actually orders by a coverage key.
        if (sortMode >= 6) loadCoverageAsync();
        else coverageWorkerId.incrementAndGet();
    }

    private void pick() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory("android.intent.category.OPEN_DOCUMENT");
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            // Do not wrap this in createChooser(): on some phones the chooser
            // resolves to nothing and shows "No apps to share to".
            startActivityForResult(i, PICK_EPUBS);
        } catch (Exception e) {
            try {
                Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
                fallback.setType("*/*");
                fallback.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                fallback.addCategory(Intent.CATEGORY_OPENABLE);
                startActivityForResult(fallback, PICK_EPUBS);
            } catch (Exception e2) {
                Toast.makeText(this, "No file picker available", Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_ANKI_PERMISSION) {
            if (grantResults.length > 0 && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                configureAnki();
            } else {
                Toast.makeText(this, "Anki permission is needed for coverage sync", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (requestCode == PICK_EPUBS) {
            ArrayList<Uri> uris = new ArrayList<Uri>();
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                    uris.add(data.getClipData().getItemAt(i).getUri());
                }
            } else if (uri != null) {
                uris.add(uri);
            }
            if (!uris.isEmpty()) importUris(uris);
        } else if (requestCode == REQ_EXPORT && uri != null) {
            exportBackupTo(uri);
        } else if (requestCode == REQ_IMPORT && uri != null) {
            importBackupFrom(uri);
        }
    }

    private void importUris(final List<Uri> uris) {
        final ProgressDialog progress = ProgressDialog.show(this, "Importing",
                "Parsing and storing " + Ui.num(uris.size()) + " EPUB file(s)…", true, false);
        new Thread(new Runnable() {
            @Override public void run() {
                final int[] added = {0};
                final Throwable[] failure = new Throwable[1];
                try {
                    added[0] = Library.importUris(MainActivity.this, uris);
                } catch (Throwable e) {
                    failure[0] = e;
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        progress.dismiss();
                        refresh();
                        if (failure[0] != null) {
                            Toast.makeText(MainActivity.this,
                                    "Import failed: " + failure[0].getMessage(),
                                    Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(MainActivity.this,
                                    "Imported " + Ui.num(added[0]) + " new EPUB(s)",
                                    Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        }).start();
    }

    private void exportBackup() {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(Backup.MIME);
        i.putExtra(Intent.EXTRA_TITLE, Backup.defaultName());
        try {
            startActivityForResult(i, REQ_EXPORT);
        } catch (Exception e) {
            Toast.makeText(this, "No file picker available", Toast.LENGTH_SHORT).show();
        }
    }

    private void exportBackupTo(final Uri uri) {
        final ProgressDialog progress = ProgressDialog.show(this, "Exporting backup",
                "Writing library backup…", true, false);
        new Thread(new Runnable() {
            @Override public void run() {
                final Throwable[] failure = new Throwable[1];
                try {
                    java.io.OutputStream out = getContentResolver().openOutputStream(uri, "wt");
                    if (out == null) throw new java.io.IOException("Can't open output");
                    try {
                        Backup.exportTo(MainActivity.this, out);
                    } finally {
                        out.close();
                    }
                } catch (Throwable e) {
                    failure[0] = e;
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        progress.dismiss();
                        refresh();
                        Toast.makeText(MainActivity.this,
                                failure[0] == null ? "Backup exported"
                                        : "Export failed: " + failure[0].getMessage(),
                                Toast.LENGTH_LONG).show();
                    }
                });
            }
        }).start();
    }

    private void confirmImportBackup() {
        new AlertDialog.Builder(this)
                .setTitle("Import backup?")
                .setMessage("This replaces the current parsed library and app settings with the backup. Copied EPUB files in app storage are not removed.")
                .setPositiveButton("Choose backup", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) { pickBackup(); }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void pickBackup() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{Backup.MIME, "application/octet-stream"});
        try {
            startActivityForResult(i, REQ_IMPORT);
        } catch (Exception e) {
            Toast.makeText(this, "No file picker available", Toast.LENGTH_SHORT).show();
        }
    }

    private void importBackupFrom(final Uri uri) {
        final ProgressDialog progress = ProgressDialog.show(this, "Importing backup",
                "Restoring library backup…", true, false);
        new Thread(new Runnable() {
            @Override public void run() {
                final Throwable[] failure = new Throwable[1];
                try {
                    java.io.InputStream in = getContentResolver().openInputStream(uri);
                    if (in == null) throw new java.io.IOException("Can't open backup");
                    try {
                        Backup.importFrom(MainActivity.this, in);
                    } finally {
                        in.close();
                    }
                    Library.rebuild(MainActivity.this);
                    KnownWords.invalidate();
                } catch (Throwable e) {
                    failure[0] = e;
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        progress.dismiss();
                        if (failure[0] == null) {
                            reloadPrefs();
                            KnownWords.invalidate();
                            refresh();
                            Toast.makeText(MainActivity.this, "Backup imported",
                                    Toast.LENGTH_LONG).show();
                        } else {
                            try { Library.rebuild(MainActivity.this); } catch (Throwable ignored) { }
                            refresh();
                            Toast.makeText(MainActivity.this,
                                    "Import failed: " + failure[0].getMessage(),
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }).start();
    }

    private static final int REQ_ANKI_PERMISSION = 45;

    private void configureAnki() {
        if (checkSelfPermission(Anki.PERMISSION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Anki.PERMISSION}, REQ_ANKI_PERMISSION);
            return;
        }
        if (!Anki.isAvailable(this)) {
            Toast.makeText(this, "AnkiDroid not available or permission not granted", Toast.LENGTH_LONG).show();
            return;
        }
        final List<Anki.Deck> decks = Anki.decks(this);
        if (decks.isEmpty()) {
            Toast.makeText(this, "No Anki decks found", Toast.LENGTH_SHORT).show();
            return;
        }
        final Anki.Config cfg = KnownWords.loadConfig(this);
        final String[] names = new String[decks.size()];
        final boolean[] checked = new boolean[decks.size()];
        HashSet<Long> selected = new HashSet<Long>(cfg.deckIds);
        for (int i = 0; i < decks.size(); i++) {
            names[i] = decks.get(i).name;
            checked[i] = selected.contains(decks.get(i).id);
        }
        new AlertDialog.Builder(this)
                .setTitle("Anki decks for coverage")
                .setMultiChoiceItems(names, checked, new DialogInterface.OnMultiChoiceClickListener() {
                    @Override public void onClick(DialogInterface d, int which, boolean isChecked) { checked[which] = isChecked; }
                })
                .setPositiveButton("Next", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        cfg.deckIds.clear(); cfg.deckNames.clear();
                        for (int i = 0; i < decks.size(); i++) {
                            if (checked[i]) { cfg.deckIds.add(decks.get(i).id); cfg.deckNames.add(decks.get(i).name); }
                        }
                        KnownWords.saveConfig(MainActivity.this, cfg);
                        configureAnkiFields(cfg);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void configureAnkiFields(final Anki.Config cfg) {
        final List<Anki.Field> fields = Anki.fields(this);
        if (fields.isEmpty()) {
            Toast.makeText(this, "No Anki note fields found", Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] names = new String[fields.size()];
        final boolean[] wordChecked = new boolean[fields.size()];
        final boolean[] readChecked = new boolean[fields.size()];
        for (int i = 0; i < fields.size(); i++) {
            Anki.Field f = fields.get(i);
            names[i] = f.label();
            wordChecked[i] = containsOrd(cfg.wordFields.get(f.modelId), f.ordinal);
            readChecked[i] = containsOrd(cfg.readingFields.get(f.modelId), f.ordinal);
        }
        new AlertDialog.Builder(this)
                .setTitle("Word fields")
                .setMultiChoiceItems(names, wordChecked, new DialogInterface.OnMultiChoiceClickListener() {
                    @Override public void onClick(DialogInterface d, int which, boolean isChecked) { wordChecked[which] = isChecked; }
                })
                .setPositiveButton("Next", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        applyFieldSelection(cfg.wordFields, fields, wordChecked);
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("Reading fields (optional)")
                                .setMultiChoiceItems(names, readChecked, new DialogInterface.OnMultiChoiceClickListener() {
                                    @Override public void onClick(DialogInterface dd, int w, boolean isChecked) { readChecked[w] = isChecked; }
                                })
                                .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                                    @Override public void onClick(DialogInterface dd, int w) {
                                        applyFieldSelection(cfg.readingFields, fields, readChecked);
                                        cfg.useFirstFieldWhenUnset = cfg.wordFields.isEmpty();
                                        KnownWords.saveConfig(MainActivity.this, cfg);
                                        Toast.makeText(MainActivity.this, "Anki config saved", Toast.LENGTH_SHORT).show();
                                    }
                                })
                                .setNegativeButton("Cancel", null)
                                .show();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static boolean containsOrd(int[] arr, int ord) {
        if (arr == null) return false;
        for (int v : arr) if (v == ord) return true;
        return false;
    }

    private static void applyFieldSelection(java.util.Map<Long, int[]> out, List<Anki.Field> fields, boolean[] checked) {
        out.clear();
        java.util.HashMap<Long, java.util.ArrayList<Integer>> tmp = new java.util.HashMap<Long, java.util.ArrayList<Integer>>();
        for (int i = 0; i < fields.size(); i++) {
            if (!checked[i]) continue;
            Anki.Field f = fields.get(i);
            java.util.ArrayList<Integer> l = tmp.get(f.modelId);
            if (l == null) { l = new java.util.ArrayList<Integer>(); tmp.put(f.modelId, l); }
            l.add(f.ordinal);
        }
        for (java.util.Map.Entry<Long, java.util.ArrayList<Integer>> e : tmp.entrySet()) {
            int[] arr = new int[e.getValue().size()];
            for (int i = 0; i < arr.length; i++) arr[i] = e.getValue().get(i);
            out.put(e.getKey(), arr);
        }
    }

    private void syncAnki() {
        if (checkSelfPermission(Anki.PERMISSION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Anki.PERMISSION}, REQ_ANKI_PERMISSION);
            return;
        }
        final Anki.Config cfg = KnownWords.loadConfig(this);
        if (cfg.deckIds.isEmpty()) {
            Toast.makeText(this, "Configure Anki decks first", Toast.LENGTH_SHORT).show();
            return;
        }
        final ProgressDialog progress = ProgressDialog.show(this, "Syncing Anki",
                "Reading selected Anki decks…", true, false);
        new Thread(new Runnable() {
            @Override public void run() {
                final Throwable[] failure = new Throwable[1];
                final int[] count = {0};
                final String[] report = {""};
                try {
                    java.util.Map<String, Integer> known = Anki.loadKnownWords(MainActivity.this, cfg);
                    count[0] = known.size();
                    if (known.isEmpty()) {
                        // Never wipe an existing known-word set because a sync
                        // silently returned nothing (provider/field mismatch).
                        failure[0] = new IllegalStateException(
                                "no words found - check the deck and field selection");
                    } else {
                        KnownWords.replaceAnki(MainActivity.this, known);
                        Library.invalidateCoverage(MainActivity.this);
                    }
                } catch (Throwable e) {
                    failure[0] = e;
                }
                if (failure[0] != null) {
                    try {
                        report[0] = Anki.diagnose(MainActivity.this, cfg) + "\nlast: " + Anki.lastDiag;
                    } catch (Throwable e) {
                        report[0] = "diagnose failed: " + e;
                    }
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        progress.dismiss();
                        refresh();
                        if (failure[0] != null) {
                            android.widget.TextView tv = new android.widget.TextView(MainActivity.this);
                            tv.setTextSize(11);
                            tv.setPadding(24, 16, 24, 16);
                            tv.setText(failure[0].getMessage() + "\n\n" + report[0]);
                            android.widget.ScrollView sv = new android.widget.ScrollView(MainActivity.this);
                            sv.addView(tv);
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("Anki sync failed")
                                    .setView(sv)
                                    .setPositiveButton("OK", null)
                                    .show();
                        } else {
                            Toast.makeText(MainActivity.this, "Synced " + Ui.num(count[0]) + " Anki words", Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }).start();
    }

    private void reloadPrefs() {
        prefs = getSharedPreferences("mokuroku", MODE_PRIVATE);
        viewMode = prefs.getInt("view", Ui.MODE_LIST);
        sortMode = prefs.getInt("sort", 0);
        sortDescending = prefs.getBoolean("desc", sortMode != 0);
        updateButtons();
        switchViews();
    }

    private void rebuild() {
        final ProgressDialog progress = ProgressDialog.show(this, "Reloading",
                "Loading stored library…", true, false);
        displayed.clear();
        listAdapter.notifyDataSetChanged();
        gridAdapter.notifyDataSetChanged();
        Ui.clearCovers();
        new Thread(new Runnable() {
            @Override public void run() {
                final Throwable[] failure = new Throwable[1];
                try {
                    Library.rebuild(MainActivity.this);
                    KnownWords.invalidate();
                } catch (Throwable e) {
                    failure[0] = e;
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        progress.dismiss();
                        refresh();
                        if (failure[0] != null) {
                            Toast.makeText(MainActivity.this,
                                    "Reload failed: " + failure[0].getMessage(),
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }).start();
    }
}
