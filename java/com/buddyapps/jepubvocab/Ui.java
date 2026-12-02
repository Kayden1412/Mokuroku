package com.buddyapps.jepubvocab;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;

final class Ui {

    static final int MODE_CARD = 0;
    static final int MODE_LIST = 1;
    static final int MODE_GRID = 2;

    private static final LruCache<Integer, Bitmap> COVERS =
            new LruCache<Integer, Bitmap>(24);

    private Ui() { }

    static void clearCovers() {
        COVERS.evictAll();
    }

    /** True when the system (and therefore the DayNight theme) is in dark mode. */
    static boolean dark(Context c) {
        return (c.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    static int primary(Context c) {
        return dark(c) ? Color.rgb(238, 238, 245) : Color.rgb(30, 30, 40);
    }

    static int secondary(Context c) {
        return dark(c) ? Color.rgb(172, 172, 188) : Color.rgb(105, 105, 120);
    }

    static int faint(Context c) {
        return dark(c) ? Color.rgb(145, 145, 162) : Color.rgb(136, 136, 153);
    }

    static int blue(Context c) {
        return dark(c) ? Color.rgb(140, 190, 255) : Color.rgb(36, 82, 140);
    }

    static int green(Context c) {
        return dark(c) ? Color.rgb(120, 225, 195) : Color.rgb(24, 100, 90);
    }

    static int dividerColor(Context c) {
        return dark(c) ? Color.rgb(80, 82, 92) : Color.rgb(220, 222, 228);
    }

    static int dp(Context c, int value) {
        return Math.round(value * c.getResources().getDisplayMetrics().density);
    }

    /** Group large counts with commas, e.g. 186743 -> 186,743. */
    static String num(long value) {
        return NumberFormat.getNumberInstance(Locale.US).format(value);
    }

    /** Format a floating-point statistic with one decimal place. */
    static String dec(double value) {
        return String.format(Locale.US, "%.1f", value);
    }

    /** Compact byte count for the Storage tab. */
    static String size(long bytes) {
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        if (bytes >= 1024L) return (bytes / 1024) + " KB";
        return bytes + " B";
    }

    /** A compact Lucide icon button, tinted for the current theme. */
    static ImageButton iconButton(Context c, int icon, String description,
                                  View.OnClickListener listener) {
        ImageButton b = new ImageButton(c);
        b.setImageResource(icon);
        b.setImageTintList(ColorStateList.valueOf(primary(c)));
        b.setScaleType(ImageButton.ScaleType.CENTER_INSIDE);
        b.setContentDescription(description);
        b.setTooltipText(description);
        TypedValue tv = new TypedValue();
        if (c.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless,
                tv, true)) b.setBackgroundResource(tv.resourceId);
        b.setOnClickListener(listener);
        return b;
    }

    static Bitmap cover(Library.BookInfo book) {
        if (book.cover == null || book.cover.length == 0) return null;
        Bitmap bm = COVERS.get(book.index);
        if (bm == null) {
            try {
                bm = BitmapFactory.decodeByteArray(book.cover, 0, book.cover.length);
                if (bm != null) COVERS.put(book.index, bm);
            } catch (Throwable e) {
                return null;
            }
        }
        return bm;
    }

    static TextView label(Context c, String text, int sp, int color, boolean bold) {
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        tv.setGravity(Gravity.CENTER_VERTICAL);
        tv.setPadding(4, 6, 4, 6);
        if (bold) tv.setTypeface(null, Typeface.BOLD);
        return tv;
    }

    static ImageView coverView(Context c, Library.BookInfo book, int wDp, int hDp) {
        ImageView iv = new ImageView(c);
        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(dp(c, wDp), dp(c, hDp));
        lp.rightMargin = dp(c, 10);
        iv.setLayoutParams(lp);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setAdjustViewBounds(false);
        Bitmap bm = cover(book);
        if (bm != null) iv.setImageBitmap(bm);
        else iv.setImageResource(android.R.drawable.ic_menu_gallery);
        return iv;
    }

    private static void selectable(Context c, View v) {
        TypedArray ta = c.getTheme().obtainStyledAttributes(
                new int[]{android.R.attr.selectableItemBackground});
        int background = 0;
        try { background = ta.getResourceId(0, 0); }
        catch (Exception ignored) { }
        finally { ta.recycle(); }
        if (background != 0) v.setBackgroundResource(background);
        else v.setBackgroundResource(android.R.drawable.list_selector_background);
    }

    static String coverageSummary(Library.Coverage cov) {
        if (cov == null || cov.totalUni <= 0) return "";
        return "Known " + dec(cov.totalOccPct()) + "% occ (" + dec(cov.matureOccPct()) + "% mature, "
                + dec(cov.youngOccPct()) + "% young) · "
                + dec(cov.totalUniPct()) + "% words · "
                + dec(cov.readablePct()) + "% readable · "
                + cov.i1Sent + " i+1";
    }

    /** Builds one library item for card, list or grid display. */
    static View bookView(Context c, Library.BookInfo book, String subtitle, int mode) {
        String sub = book.summary();
        if (subtitle != null && !subtitle.isEmpty()) sub = subtitle + "  ·  " + sub;
        Library.Coverage cov = book.coverage;
        String covText = coverageSummary(cov);

        if (mode == MODE_GRID) {
            LinearLayout box = new LinearLayout(c);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(c, 8), dp(c, 8), dp(c, 8), dp(c, 12));
            selectable(c, box);
            ImageView iv = coverView(c, book, 140, 190);
            LinearLayout.LayoutParams ilp =
                    new LinearLayout.LayoutParams(dp(c, 140), dp(c, 190));
            ilp.gravity = Gravity.CENTER_HORIZONTAL;
            iv.setLayoutParams(ilp);
            box.addView(iv);
            TextView title = label(c, book.title, 13, primary(c), true);
            title.setMaxLines(2);
            box.addView(title);
            TextView stats = label(c, sub, 10, secondary(c), false);
            stats.setMaxLines(3);
            box.addView(stats);
            if (!covText.isEmpty()) {
                TextView cv = label(c, covText, 10, green(c), false);
                cv.setMaxLines(3);
                box.addView(cv);
            }
            return box;
        }

        int imageW = mode == MODE_CARD ? 84 : 52;
        int imageH = mode == MODE_CARD ? 116 : 72;
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(c, mode == MODE_CARD ? 14 : 10), dp(c, 10),
                dp(c, 10), dp(c, 10));
        selectable(c, row);
        row.addView(coverView(c, book, imageW, imageH));
        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView title = label(c, book.title, mode == MODE_CARD ? 16 : 15,
                primary(c), true);
        title.setMaxLines(2);
        texts.addView(title);
        TextView stats = label(c, sub, 11, secondary(c), false);
        stats.setMaxLines(4);
        texts.addView(stats);
        if (!covText.isEmpty()) {
            TextView cv = label(c, covText, 11, green(c), false);
            cv.setMaxLines(3);
            texts.addView(cv);
        }
        row.addView(texts, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    static LinearLayout bookRow(Context c, Library.BookInfo book, String subtitle) {
        // Used by the "similar books" lists.
        LinearLayout row = (LinearLayout) bookView(c, book, subtitle, MODE_LIST);
        return row;
    }

    static void openBook(Context c, int bookIndex) {
        Intent i = new Intent(c, BookActivity.class);
        i.putExtra("book", bookIndex);
        c.startActivity(i);
    }

    static void openPage(Context c, int bookIndex, int pageIndex) {
        Intent i = new Intent(c, PageActivity.class);
        i.putExtra("book", bookIndex);
        i.putExtra("page", pageIndex);
        c.startActivity(i);
    }

    static void openReader(Context c, int bookIndex) {
        Intent i = new Intent(c, ReaderActivity.class);
        i.putExtra("book", bookIndex);
        c.startActivity(i);
    }

    static void wordDialog(final Activity a, final String word, String snippet) {
        wordDialog(a, word, snippet, null);
    }

    static void wordDialog(final Activity a, final String word, String snippet, final Runnable onChange) {
        if (!JMDict.isLoaded()) {
            final String text = snippet;
            new Thread(new Runnable() {
                @Override public void run() {
                    JMDict.load(a.getApplicationContext());
                    a.runOnUiThread(new Runnable() {
                        @Override public void run() { wordDialogReady(a, word, text, onChange); }
                    });
                }
            }).start();
            return;
        }
        wordDialogReady(a, word, snippet, onChange);
    }

    private static void wordDialogReady(final Activity a, final String word, String snippet, final Runnable onChange) {
        StringBuilder message = new StringBuilder();
        if (snippet != null && !snippet.isEmpty()) message.append(snippet).append("\n\n");
        int state = KnownWords.state(a, word);
        if (state == KnownWords.MATURE) message.append("State: mature\n\n");
        else if (state == KnownWords.YOUNG) message.append("State: young\n\n");
        List<JMDict.Hit> hits = JMDict.lookup(word);
        if (hits.isEmpty()) {
            if (message.length() == 0) message.append("Saved from your books.");
        } else {
            message.append("JMdict\n");
            for (int i = 0; i < Math.min(3, hits.size()); i++) {
                JMDict.Hit hit = hits.get(i);
                JMDict.Entry e = hit.entry;
                message.append("\n").append(e.word);
                if (!e.reading.isEmpty() && !e.reading.equals(e.word))
                    message.append("  [").append(e.reading).append("]");
                message.append("\n");
                for (int j = 0; j < Math.min(3, e.glosses.size()); j++) {
                    message.append("  ").append(e.glosses.get(j)).append("\n");
                }
                if (!hit.trace.isEmpty() && !hit.matched.equals(e.word)) {
                    message.append("  (").append(hit.matched);
                    for (String step : hit.trace) message.append(" ← ").append(step);
                    message.append(")\n");
                }
            }
            message.append("\nDefinitions: JMdict (EDRDG)\n");
        }
        final String[] states = {"Unknown", "Young", "Mature"};
        int checked = state == KnownWords.MATURE ? 2 : state == KnownWords.YOUNG ? 1 : 0;
        final android.widget.RadioGroup group = new android.widget.RadioGroup(a);
        group.setOrientation(android.widget.LinearLayout.VERTICAL);
        for (int i = 0; i < states.length; i++) {
            android.widget.RadioButton rb = new android.widget.RadioButton(a);
            rb.setId(i + 100);
            rb.setText(states[i]);
            rb.setTextColor(primary(a));
            group.addView(rb);
        }
        group.check(checked + 100);
        TextView info = label(a, message.toString(), 14, primary(a), false);
        info.setPadding(dp(a, 20), dp(a, 8), dp(a, 20), 0);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(info);
        group.setPadding(dp(a, 12), dp(a, 8), dp(a, 12), 0);
        box.addView(group);
        android.widget.ScrollView scroller = new android.widget.ScrollView(a);
        scroller.addView(box);
        new AlertDialog.Builder(a)
                .setTitle(word)
                .setView(scroller)
                .setPositiveButton("Save state", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        int sel = group.getCheckedRadioButtonId() - 100;
                        if (sel < 0) sel = 0;
                        int newState = sel == 2 ? KnownWords.MATURE : sel == 1 ? KnownWords.YOUNG : KnownWords.UNKNOWN;
                        KnownWords.setManual(a, word, newState);
                        Library.invalidateCoverage(a);
                        if (onChange != null) onChange.run();
                        Toast.makeText(a, "Saved: " + states[sel], Toast.LENGTH_SHORT).show();
                    }
                })
                .setNeutralButton("Jisho", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        try {
                            a.startActivity(new Intent(Intent.ACTION_VIEW,
                                    Uri.parse("https://jisho.org/search/" + Uri.encode(word))));
                        } catch (Exception e) {
                            Toast.makeText(a, "No browser available", Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(dividerColor(c));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 1);
        lp.topMargin = 10;
        lp.bottomMargin = 10;
        v.setLayoutParams(lp);
        return v;
    }
}
