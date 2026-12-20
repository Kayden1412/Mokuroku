package com.buddyapps.jepubvocab;

import android.app.Activity;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public class BookActivity extends Activity {

    private static final String[] VIEW_NAMES = {"Card", "List", "Grid"};

    private int bookIndex;
    private int minMatch;
    private boolean excludeSameAuthor;
    private ImageButton authorButton;
    private List<Library.SimilarInfo> allSimilar = new ArrayList<Library.SimilarInfo>();
    private boolean computingSimilar = true;
    private final ArrayList<Library.SimilarInfo> displayed = new ArrayList<Library.SimilarInfo>();
    private int similarViewMode;
    private ImageButton similarViewButton;
    private FrameLayout similarHolder;
    private ListView similarList;
    private GridView similarGrid;
    private ArrayAdapter<Library.SimilarInfo> similarListAdapter;
    private ArrayAdapter<Library.SimilarInfo> similarGridAdapter;
    private TextView filterLabel;
    private TextView emptyNote;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        bookIndex = getIntent().getIntExtra("book", -1);
        if (!valid()) { finish(); return; }
        Library.ensureBookLoaded(this, bookIndex);
        minMatch = getSharedPreferences("mokuroku", MODE_PRIVATE)
                .getInt("min_match", 0);
        excludeSameAuthor = getSharedPreferences("mokuroku", MODE_PRIVATE)
                .getBoolean("exclude_same_author", false);
        similarViewMode = getSharedPreferences("mokuroku", MODE_PRIVATE)
                .getInt("similar_view", Ui.MODE_LIST);
        if (similarViewMode < 0 || similarViewMode > 2) similarViewMode = Ui.MODE_LIST;
        final Library.BookInfo book = Library.books.get(bookIndex);
        Ui.applyWindowStyle(this);
        setTitle(book.title);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.bg(this));
        root.addView(Ui.topBar(this, book.title, true));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 12));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setBackground(Ui.roundedShape(this, Ui.surfaceContainer(this), 14, true));
        header.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12));
        header.addView(Ui.coverView(this, book, 72, 100));
        LinearLayout heading = new LinearLayout(this);
        heading.setOrientation(LinearLayout.VERTICAL);
        TextView title = Ui.label(this, book.title, 18, Ui.primary(this), true);
        title.setMaxLines(3);
        heading.addView(title);
        TextView diffBadge = Ui.difficultyBadge(this, book.difficulty, 11);
        if (diffBadge != null) heading.addView(diffBadge);
        String subtitle = book.fileName;
        if (book.author != null && !book.author.trim().isEmpty()) {
            subtitle += "  ·  " + book.author.trim();
        }
        subtitle += "  ·  " + book.summary();
        final TextView statsLabel = Ui.label(this, subtitle, 11, Ui.secondary(this), false);
        heading.addView(statsLabel);
        final TextView covLabel = Ui.label(this, "", 11, Ui.green(this), false);
        covLabel.setVisibility(View.GONE);
        heading.addView(covLabel);
        header.addView(heading, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(header);
        root.addView(body);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
        buttons.addView(action(R.drawable.ic_vocab, "Read pages", new View.OnClickListener() {
            @Override public void onClick(View v) { Ui.openReader(BookActivity.this, bookIndex); }
        }));
        buttons.addView(action(R.drawable.ic_notes, "Vocabulary", new View.OnClickListener() {
            @Override public void onClick(View v) {
                android.content.Intent i = new android.content.Intent(
                        BookActivity.this, VocabActivity.class);
                i.putExtra("book", bookIndex);
                startActivity(i);
            }
        }));
        buttons.addView(action(R.drawable.ic_delete, "Delete book", new View.OnClickListener() {
            @Override public void onClick(View v) { confirmDelete(); }
        }));
        authorButton = action(R.drawable.ic_author, "Exclude same author",
                new View.OnClickListener() {
            @Override public void onClick(View v) {
                excludeSameAuthor = !excludeSameAuthor;
                getSharedPreferences("mokuroku", MODE_PRIVATE).edit()
                        .putBoolean("exclude_same_author", excludeSameAuthor).apply();
                updateAuthorButton();
                applyFilter();
            }
        });
        buttons.addView(authorButton);
        updateAuthorButton();
        root.addView(buttons);

        root.addView(Ui.divider(this));
        LinearLayout similarHead = new LinearLayout(this);
        similarHead.setOrientation(LinearLayout.HORIZONTAL);
        similarHead.setGravity(Gravity.CENTER_VERTICAL);
        similarHead.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 12), 0);
        similarHead.addView(Ui.label(this, "Books with similar content", 16,
                Ui.primary(this), true), new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        similarViewButton = Ui.iconButton(this, R.drawable.ic_view_list,
                "View similar books", new View.OnClickListener() {
            @Override public void onClick(View v) { chooseSimilarView(); }
        });
        similarHead.addView(similarViewButton, new LinearLayout.LayoutParams(
                Ui.dp(this, 44), Ui.dp(this, 44)));
        root.addView(similarHead);
        TextView similarNote = Ui.label(this,
                "Based on shared words and character patterns across your library.",
                12, Ui.faint(this), false);
        similarNote.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        root.addView(similarNote);

        // Similarity scans the whole library; compute it off the UI thread so
        // opening a book stays instant. Results are cached by Library.
        allSimilar = new ArrayList<Library.SimilarInfo>();

        LinearLayout filter = new LinearLayout(this);
        filter.setOrientation(LinearLayout.HORIZONTAL);
        filter.setGravity(Gravity.CENTER_VERTICAL);
        filter.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        filterLabel = Ui.label(this, "", 13, Ui.secondary(this), false);
        filterLabel.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Ui.M3Slider seek = new Ui.M3Slider(this);
        seek.setContentDescription("Minimum match percentage");
        seek.setMax(100);
        seek.setProgress(minMatch);
        seek.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 180), Ui.dp(this, 40)));
        seek.setOnProgressListener(new Ui.M3Slider.ProgressListener() {
            @Override public void onProgress(int progress) {
                minMatch = progress;
                getSharedPreferences("mokuroku", MODE_PRIVATE).edit()
                        .putInt("min_match", minMatch).apply();
                applyFilter();
            }
        });
        filter.addView(filterLabel);
        filter.addView(seek);
        root.addView(filter);

        similarHolder = new FrameLayout(this);
        root.addView(similarHolder, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        similarList = new ListView(this);
        similarList.setDivider(null);
        similarList.setDividerHeight(Ui.dp(this, 8));
        similarList.setPadding(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 12));
        similarList.setClipToPadding(false);
        similarGrid = new GridView(this);
        similarGrid.setNumColumns(2);
        similarGrid.setHorizontalSpacing(Ui.dp(this, 12));
        similarGrid.setVerticalSpacing(Ui.dp(this, 12));
        similarGrid.setPadding(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 12));
        similarGrid.setClipToPadding(false);
        similarGrid.setGravity(Gravity.CENTER);

        emptyNote = Ui.label(this, "", 14, Ui.faint(this), false);
        emptyNote.setGravity(Gravity.CENTER);
        emptyNote.setPadding(Ui.dp(this, 16), Ui.dp(this, 24), Ui.dp(this, 16), Ui.dp(this, 24));
        emptyNote.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        similarListAdapter = new ArrayAdapter<Library.SimilarInfo>(this,
                android.R.layout.simple_list_item_1, displayed) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                Library.SimilarInfo s = getItem(position);
                Library.BookInfo other = Library.books.get(s.bookIndex);
                String subtitle = s.percent() + "% match";
                if (!s.sharedText().isEmpty()) subtitle += "  ·  " + s.sharedText();
                int mode = similarViewMode == Ui.MODE_CARD ? Ui.MODE_CARD : Ui.MODE_LIST;
                return Ui.bookView(BookActivity.this, other, subtitle, mode);
            }
        };
        similarGridAdapter = new ArrayAdapter<Library.SimilarInfo>(this,
                android.R.layout.simple_list_item_1, displayed) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                Library.SimilarInfo s = getItem(position);
                Library.BookInfo other = Library.books.get(s.bookIndex);
                String subtitle = s.percent() + "% match";
                if (!s.sharedText().isEmpty()) subtitle += "  ·  " + s.sharedText();
                return Ui.bookView(BookActivity.this, other, subtitle, Ui.MODE_GRID);
            }
        };
        similarList.setAdapter(similarListAdapter);
        similarGrid.setAdapter(similarGridAdapter);
        AdapterView.OnItemClickListener click = new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                Ui.openBook(BookActivity.this, displayed.get(pos).bookIndex);
            }
        };
        similarList.setOnItemClickListener(click);
        similarGrid.setOnItemClickListener(click);
        updateSimilarViewButton();
        switchSimilarViews();

        applyFilter();
        Ui.applySystemBarInsets(root);
        setContentView(root);

        final Library.BookInfo source = book;
        new Thread(new Runnable() {
            @Override public void run() {
                final Library.Coverage cov = Library.coverageFor(BookActivity.this, source);
                final List<Library.SimilarInfo> found;
                try {
                    found = Library.similarToBook(BookActivity.this, source);
                } catch (Throwable e) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (isFinishing()) return;
                            showCoverage(covLabel, cov);
                            computingSimilar = false;
                            applyFilter();
                        }
                    });
                    return;
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (isFinishing()) return;
                        showCoverage(covLabel, cov);
                        allSimilar = found;
                        computingSimilar = false;
                        applyFilter();
                    }
                });
            }
        }).start();
    }

    private void chooseSimilarView() {
        Ui.showChoiceDialog(this, "Display similar books as", VIEW_NAMES, similarViewMode,
                new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface d, int which) {
                similarViewMode = which;
                getSharedPreferences("mokuroku", MODE_PRIVATE).edit()
                        .putInt("similar_view", which).apply();
                d.dismiss();
                updateSimilarViewButton();
                switchSimilarViews();
                applyFilter();
            }
        });
    }

    private void updateSimilarViewButton() {
        if (similarViewButton == null) return;
        int icon = similarViewMode == Ui.MODE_GRID ? R.drawable.ic_view_grid
                : similarViewMode == Ui.MODE_LIST ? R.drawable.ic_view_list
                : R.drawable.ic_view_card;
        similarViewButton.setImageResource(icon);
        String desc = "View: " + VIEW_NAMES[similarViewMode];
        similarViewButton.setContentDescription(desc);
        similarViewButton.setTooltipText(desc);
    }

    private void switchSimilarViews() {
        if (similarHolder == null) return;
        boolean asGrid = similarViewMode == Ui.MODE_GRID;
        similarHolder.removeAllViews();
        similarHolder.addView(asGrid ? similarGrid : similarList);
        similarHolder.addView(emptyNote);
        similarList.setEmptyView(emptyNote);
        similarGrid.setEmptyView(emptyNote);
    }

    private void applyFilter() {
        filterLabel.setText("Minimum match: " + minMatch + "%");
        displayed.clear();
        Library.BookInfo source = Library.books.get(bookIndex);
        for (Library.SimilarInfo s : allSimilar) {
            if (s.percentValue() < minMatch) continue;
            if (excludeSameAuthor
                    && sameAuthor(source, Library.books.get(s.bookIndex))) continue;
            displayed.add(s);
        }
        if (similarListAdapter != null) similarListAdapter.notifyDataSetChanged();
        if (similarGridAdapter != null) similarGridAdapter.notifyDataSetChanged();
        if (emptyNote != null) {
            emptyNote.setVisibility(displayed.isEmpty() ? View.VISIBLE : View.GONE);
            if (computingSimilar) {
                emptyNote.setText("Finding similar books…");
            } else if (allSimilar.isEmpty()) {
                emptyNote.setText("Add more EPUBs to see similar books here.");
            } else {
                String note = "No books match at least " + minMatch + "%.";
                if (excludeSameAuthor) note += " Same-author books are excluded.";
                emptyNote.setText(note);
            }
        }
    }

    private static void showCoverage(TextView label, Library.Coverage cov) {
        String text = Ui.coverageSummary(cov);
        label.setText(text);
        label.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void updateAuthorButton() {
        int color = excludeSameAuthor ? Ui.m3Primary(this) : Ui.onSecondaryContainer(this);
        authorButton.setBackground(Ui.rippleSurface(this,
                excludeSameAuthor ? Ui.primaryContainer(this) : Ui.secondaryContainer(this),
                20, false));
        authorButton.setImageTintList(ColorStateList.valueOf(color));
        String description = (excludeSameAuthor ? "Include" : "Exclude")
                + " books by the same author";
        authorButton.setContentDescription(description);
        authorButton.setTooltipText(description);
    }

    private static boolean sameAuthor(Library.BookInfo a, Library.BookInfo b) {
        if (a.author == null || b.author == null) return false;
        String x = a.author.trim().toLowerCase(java.util.Locale.ROOT);
        String y = b.author.trim().toLowerCase(java.util.Locale.ROOT);
        return !x.isEmpty() && x.equals(y);
    }

    private ImageButton action(int icon, String description, View.OnClickListener listener) {
        ImageButton b = Ui.iconButton(this, icon, description, listener);
        b.setBackground(Ui.rippleSurface(this, Ui.secondaryContainer(this), 20, false));
        b.setImageTintList(ColorStateList.valueOf(Ui.onSecondaryContainer(this)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, Ui.dp(this, 44), 1f);
        lp.setMargins(Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 10));
        b.setLayoutParams(lp);
        return b;
    }

    private boolean valid() {
        return bookIndex >= 0 && bookIndex < Library.books.size();
    }

    private void confirmDelete() {
        final Library.BookInfo book = Library.books.get(bookIndex);
        Ui.confirmDialog(this, "Delete " + book.title + "?",
                "Removes the imported EPUB and its parsed data from this app.",
                "Delete", new Runnable() {
            @Override public void run() {
                Library.deleteBook(BookActivity.this, book);
                Toast.makeText(BookActivity.this, "Deleted", Toast.LENGTH_SHORT).show();
                finish();
            }
        });
    }
}
