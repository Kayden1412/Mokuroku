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
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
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
        return outlineVariant(c);
    }

    // ---- Material 3 / Material You color tokens ----

    private static int sysColor(Context c, int resId, int fallback) {
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                return c.getColor(resId);
            } catch (Throwable ignored) { }
        }
        return fallback;
    }

    static int bg(Context c) {
        if (dark(c)) {
            return sysColor(c, android.R.color.system_neutral1_900, Color.rgb(20, 18, 24));
        }
        return sysColor(c, android.R.color.system_neutral1_10, Color.rgb(255, 251, 254));
    }

    static int surface(Context c) {
        return bg(c);
    }

    static int surfaceContainer(Context c) {
        if (dark(c)) {
            return sysColor(c, android.R.color.system_neutral1_800, Color.rgb(33, 31, 38));
        }
        return sysColor(c, android.R.color.system_neutral1_50, Color.rgb(243, 237, 247));
    }

    static int surfaceContainerHigh(Context c) {
        if (dark(c)) {
            return sysColor(c, android.R.color.system_neutral1_700, Color.rgb(43, 41, 48));
        }
        return sysColor(c, android.R.color.system_neutral1_100, Color.rgb(236, 230, 240));
    }

    static int m3Primary(Context c) {
        if (dark(c)) {
            return sysColor(c, android.R.color.system_accent1_200, Color.rgb(208, 188, 255));
        }
        return sysColor(c, android.R.color.system_accent1_600, Color.rgb(103, 80, 164));
    }

    static int onPrimary(Context c) {
        if (dark(c)) {
            return sysColor(c, android.R.color.system_accent1_800, Color.rgb(56, 30, 114));
        }
        return Color.WHITE;
    }

    static int primaryContainer(Context c) {
        if (dark(c)) {
            return sysColor(c, android.R.color.system_accent1_700, Color.rgb(79, 55, 139));
        }
        return sysColor(c, android.R.color.system_accent1_100, Color.rgb(234, 221, 255));
    }

    static int onPrimaryContainer(Context c) {
        if (dark(c)) {
            return sysColor(c, android.R.color.system_accent1_100, Color.rgb(234, 221, 255));
        }
        return sysColor(c, android.R.color.system_accent1_900, Color.rgb(33, 0, 93));
    }

    static int secondaryContainer(Context c) {
        if (dark(c)) {
            return sysColor(c, android.R.color.system_accent2_700, Color.rgb(74, 68, 88));
        }
        return sysColor(c, android.R.color.system_accent2_100, Color.rgb(232, 222, 248));
    }

    static int onSecondaryContainer(Context c) {
        if (dark(c)) {
            return sysColor(c, android.R.color.system_accent2_100, Color.rgb(232, 222, 248));
        }
        return sysColor(c, android.R.color.system_accent2_900, Color.rgb(29, 25, 43));
    }

    static int outlineVariant(Context c) {
        if (dark(c)) {
            return sysColor(c, android.R.color.system_neutral2_700, Color.rgb(73, 69, 79));
        }
        return sysColor(c, android.R.color.system_neutral2_200, Color.rgb(202, 196, 208));
    }

    static int errorColor(Context c) {
        return dark(c) ? Color.rgb(242, 184, 181) : Color.rgb(179, 38, 30);
    }

    static int errorContainer(Context c) {
        return dark(c) ? Color.rgb(140, 29, 24) : Color.rgb(249, 222, 220);
    }

    static void applyWindowStyle(Activity a) {
        Window w = a.getWindow();
        if (w == null) return;
        View decor = w.getDecorView();

        if (Build.VERSION.SDK_INT >= 30) {
            // Edge-to-edge on Android 11+; the root view pads itself with the
            // system-bar and cutout insets via applySystemBarInsets().
            w.setDecorFitsSystemWindows(false);
            if (Build.VERSION.SDK_INT < 35) {
                w.setStatusBarColor(Color.TRANSPARENT);
                w.setNavigationBarColor(Color.TRANSPARENT);
            }
            WindowInsetsController controller = w.getInsetsController();
            if (controller != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(dark(a) ? 0 : mask, mask);
            }
        } else {
            // Legacy edge-to-edge: draw behind the bars and pad the root view.
            w.setStatusBarColor(bg(a));
            w.setNavigationBarColor(surfaceContainer(a));
            if (decor != null) {
                int flags = decor.getSystemUiVisibility();
                flags |= View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
                if (dark(a)) {
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                } else {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
                decor.setSystemUiVisibility(flags);
            }
        }
    }

    /** Pads a root view below the status bar/cutout and above the navigation bar. */
    static void applySystemBarInsets(final View target) {
        if (target == null) return;
        final int baseLeft = target.getPaddingLeft();
        final int baseTop = target.getPaddingTop();
        final int baseRight = target.getPaddingRight();
        final int baseBottom = target.getPaddingBottom();
        target.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int left = 0, top = 0, right = 0, bottom = 0;
                if (Build.VERSION.SDK_INT >= 30) {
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
                v.setPadding(baseLeft + left, baseTop + top,
                        baseRight + right, baseBottom + bottom);
                return insets;
            }
        });
        target.requestApplyInsets();
    }

    // ---- Material 3 reusable components ----

    static RippleDrawable rippleSurface(Context c, int fillColor, int radiusDp, boolean border) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fillColor);
        shape.setCornerRadius(dp(c, radiusDp));
        if (border) {
            shape.setStroke(Math.max(1, dp(c, 1) / 2), outlineVariant(c));
        }
        int ripple = dark(c) ? Color.argb(40, 255, 255, 255) : Color.argb(32, 0, 0, 0);
        return new RippleDrawable(ColorStateList.valueOf(ripple), shape, null);
    }

    static GradientDrawable roundedShape(Context c, int fillColor, int radiusDp, boolean border) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fillColor);
        shape.setCornerRadius(dp(c, radiusDp));
        if (border) {
            shape.setStroke(Math.max(1, dp(c, 1) / 2), outlineVariant(c));
        }
        return shape;
    }

    static Button filledButton(Context c, String text, View.OnClickListener listener) {
        return m3Button(c, text, m3Primary(c), onPrimary(c), false, listener);
    }

    static Button tonalButton(Context c, String text, View.OnClickListener listener) {
        return m3Button(c, text, secondaryContainer(c), onSecondaryContainer(c), false, listener);
    }

    static Button outlinedButton(Context c, String text, View.OnClickListener listener) {
        return m3Button(c, text, Color.TRANSPARENT, m3Primary(c), true, listener);
    }

    static Button dangerButton(Context c, String text, View.OnClickListener listener) {
        return m3Button(c, text, errorContainer(c), errorColor(c), false, listener);
    }

    private static Button m3Button(Context c, String text, int fill, int textColor,
                                   boolean border, View.OnClickListener listener) {
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextColor(textColor);
        b.setBackground(rippleSurface(c, fill, 20, border));
        b.setStateListAnimator(null);
        int h = dp(c, 16);
        int v = dp(c, 8);
        b.setPadding(h, v, h, v);
        b.setMinHeight(dp(c, 40));
        b.setMinimumHeight(dp(c, 40));
        if (listener != null) b.setOnClickListener(listener);
        return b;
    }

    static ImageButton fab(Context c, int iconRes, String desc, View.OnClickListener listener) {
        ImageButton b = new ImageButton(c);
        b.setImageResource(iconRes);
        b.setImageTintList(ColorStateList.valueOf(onPrimaryContainer(c)));
        b.setContentDescription(desc);
        b.setScaleType(ImageView.ScaleType.CENTER);
        b.setBackground(rippleSurface(c, primaryContainer(c), 16, false));
        b.setElevation(dp(c, 6));
        int size = dp(c, 56);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size);
        lp.gravity = Gravity.BOTTOM | Gravity.END;
        int m = dp(c, 16);
        lp.setMargins(m, m, m, m);
        b.setLayoutParams(lp);
        if (listener != null) b.setOnClickListener(listener);
        b.bringToFront();
        return b;
    }

    static void showChoiceDialog(final Context c, String title, String[] items,
                                 int selected, final DialogInterface.OnClickListener listener) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundedShape(c, surfaceContainerHigh(c), 24, false));
        int p = dp(c, 16);
        box.setPadding(p, dp(c, 20), p, dp(c, 16));

        TextView tv = label(c, title, 18, primary(c), true);
        tv.setPadding(dp(c, 8), 0, dp(c, 8), dp(c, 12));
        box.addView(tv);

        final AlertDialog dlg = new AlertDialog.Builder(c).setView(box).create();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }

        android.widget.ScrollView scroll = new android.widget.ScrollView(c);
        LinearLayout list = new LinearLayout(c);
        list.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            boolean active = i == selected;
            TextView row = label(c, (active ? "●  " : "○  ") + items[i], 14,
                    active ? onSecondaryContainer(c) : primary(c), active);
            row.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
            row.setBackground(rippleSurface(c,
                    active ? secondaryContainer(c) : Color.TRANSPARENT, 16, false));
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (listener != null) listener.onClick(dlg, idx);
                    else dlg.dismiss();
                }
            });
            list.addView(row);
        }
        scroll.addView(list);
        box.addView(scroll);
        dlg.show();
    }

    static void confirmDialog(final Activity a, String title, String message,
                              String confirmLabel, final Runnable onConfirm) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundedShape(a, surfaceContainerHigh(a), 24, false));
        int p = dp(a, 20);
        box.setPadding(p, dp(a, 20), p, dp(a, 14));

        TextView tv = label(a, title, 18, primary(a), true);
        tv.setPadding(dp(a, 4), 0, dp(a, 4), dp(a, 8));
        box.addView(tv);
        TextView msg = label(a, message, 14, secondary(a), false);
        msg.setPadding(dp(a, 4), 0, dp(a, 4), dp(a, 14));
        box.addView(msg);

        LinearLayout buttons = new LinearLayout(a);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.END);
        final AlertDialog dlg = new AlertDialog.Builder(a).setView(box).create();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }
        Button cancel = outlinedButton(a, "Cancel", new View.OnClickListener() {
            @Override public void onClick(View v) { dlg.dismiss(); }
        });
        Button ok = dangerButton(a, confirmLabel, new View.OnClickListener() {
            @Override public void onClick(View v) {
                dlg.dismiss();
                if (onConfirm != null) onConfirm.run();
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = dp(a, 8);
        buttons.addView(cancel);
        buttons.addView(ok, blp);
        box.addView(buttons);
        dlg.show();
    }

    interface StateFilterCallback {
        void onFilter(int mask, boolean exclude);
    }

    static void showStateFilterDialog(final Activity a, int initialMask,
                                      boolean initialExclude,
                                      final StateFilterCallback callback) {
        final String[] states = {"Unknown", "Young", "Mature"};
        final int[] mask = {initialMask & 7};
        final boolean[] exclude = {initialExclude && mask[0] != 0};

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundedShape(a, surfaceContainerHigh(a), 24, false));
        int p = dp(a, 20);
        box.setPadding(p, dp(a, 20), p, dp(a, 14));

        TextView title = label(a, "Filter by word state", 18, primary(a), true);
        title.setPadding(dp(a, 4), 0, dp(a, 4), dp(a, 4));
        box.addView(title);
        TextView hint = label(a, "Select one or more states, then choose to include or exclude them.",
                12, secondary(a), false);
        hint.setPadding(dp(a, 4), 0, dp(a, 4), dp(a, 12));
        box.addView(hint);

        final TextView[] chips = new TextView[states.length];
        final Runnable refreshChips = new Runnable() {
            @Override public void run() {
                for (int i = 0; i < chips.length; i++) {
                    boolean active = (mask[0] & (1 << i)) != 0;
                    chips[i].setTextColor(active ? onSecondaryContainer(a) : primary(a));
                    chips[i].setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
                    chips[i].setBackground(rippleSurface(a,
                            active ? secondaryContainer(a) : Color.TRANSPARENT, 18, !active));
                }
            }
        };
        LinearLayout stateRow = new LinearLayout(a);
        stateRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < states.length; i++) {
            final int idx = i;
            TextView chip = new TextView(a);
            chip.setText(states[i]);
            chip.setTextSize(13);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(a, 6), dp(a, 10), dp(a, 6), dp(a, 10));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) clp.leftMargin = dp(a, 8);
            chip.setLayoutParams(clp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    mask[0] ^= (1 << idx);
                    refreshChips.run();
                }
            });
            chips[i] = chip;
            stateRow.addView(chip);
        }
        refreshChips.run();
        box.addView(stateRow);

        TextView modeLabel = label(a, "Filter mode", 12, secondary(a), true);
        modeLabel.setPadding(dp(a, 4), dp(a, 14), dp(a, 4), dp(a, 6));
        box.addView(modeLabel);

        final TextView[] modeChips = new TextView[2];
        final String[] modeNames = {"Include selected", "Exclude selected"};
        final Runnable refreshMode = new Runnable() {
            @Override public void run() {
                for (int i = 0; i < modeChips.length; i++) {
                    boolean active = (i == 1) == exclude[0];
                    modeChips[i].setTextColor(active ? onPrimaryContainer(a) : primary(a));
                    modeChips[i].setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
                    modeChips[i].setBackground(rippleSurface(a,
                            active ? primaryContainer(a) : Color.TRANSPARENT, 18, !active));
                }
            }
        };
        LinearLayout modeRow = new LinearLayout(a);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < modeNames.length; i++) {
            final int idx = i;
            TextView chip = new TextView(a);
            chip.setText(modeNames[i]);
            chip.setTextSize(13);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(a, 6), dp(a, 10), dp(a, 6), dp(a, 10));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) clp.leftMargin = dp(a, 8);
            chip.setLayoutParams(clp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    exclude[0] = idx == 1;
                    refreshMode.run();
                }
            });
            modeChips[i] = chip;
            modeRow.addView(chip);
        }
        refreshMode.run();
        box.addView(modeRow);

        LinearLayout buttons = new LinearLayout(a);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.END);
        buttons.setPadding(0, dp(a, 14), 0, 0);
        final AlertDialog dlg = new AlertDialog.Builder(a).setView(box).create();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }
        Button clear = outlinedButton(a, "Clear", new View.OnClickListener() {
            @Override public void onClick(View v) {
                dlg.dismiss();
                if (callback != null) callback.onFilter(0, false);
            }
        });
        Button cancel = outlinedButton(a, "Cancel", new View.OnClickListener() {
            @Override public void onClick(View v) { dlg.dismiss(); }
        });
        Button apply = filledButton(a, "Apply", new View.OnClickListener() {
            @Override public void onClick(View v) {
                int m = mask[0] & 7;
                boolean ex = m != 0 && exclude[0];
                dlg.dismiss();
                if (callback != null) callback.onFilter(m, ex);
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = dp(a, 6);
        buttons.addView(clear);
        buttons.addView(cancel, blp);
        buttons.addView(apply, blp);
        box.addView(buttons);
        dlg.show();
    }

    static LinearLayout searchBar(final Context c, String hint, EditText[] outEdit) {
        LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(roundedShape(c, surfaceContainerHigh(c), 24, false));
        int h = dp(c, 16);
        bar.setPadding(h, dp(c, 2), dp(c, 8), dp(c, 2));

        final EditText edit = new EditText(c);
        edit.setHint(hint);
        edit.setHintTextColor(faint(c));
        edit.setTextColor(primary(c));
        edit.setTextSize(14);
        edit.setSingleLine(true);
        edit.setBackground(null);
        edit.setPadding(0, dp(c, 10), dp(c, 8), dp(c, 10));
        edit.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView clear = new TextView(c);
        clear.setText("×");
        clear.setTextSize(18);
        clear.setTextColor(secondary(c));
        clear.setGravity(Gravity.CENTER);
        int cs = dp(c, 32);
        clear.setLayoutParams(new LinearLayout.LayoutParams(cs, cs));
        clear.setBackground(rippleSurface(c, Color.TRANSPARENT, 16, false));
        clear.setVisibility(View.GONE);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { edit.setText(""); }
        });
        edit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int d) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int d) { }
            @Override public void afterTextChanged(Editable s) {
                clear.setVisibility(s != null && s.length() > 0 ? View.VISIBLE : View.GONE);
            }
        });

        bar.addView(edit);
        bar.addView(clear);
        if (outEdit != null && outEdit.length > 0) outEdit[0] = edit;
        return bar;
    }

    static LinearLayout topBar(final Activity a, String title, boolean showBack, View... actions) {
        LinearLayout bar = new LinearLayout(a);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(bg(a));
        int h = dp(a, 12);
        int v = dp(a, 8);
        bar.setPadding(h, v, h, v);

        if (showBack) {
            TextView back = new TextView(a);
            back.setText("←");
            back.setTextSize(20);
            back.setTextColor(primary(a));
            back.setGravity(Gravity.CENTER);
            int bs = dp(a, 40);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(bs, bs);
            blp.rightMargin = dp(a, 4);
            back.setLayoutParams(blp);
            back.setBackground(rippleSurface(a, Color.TRANSPARENT, 20, false));
            back.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { a.finish(); }
            });
            bar.addView(back);
        }

        TextView titleView = new TextView(a);
        titleView.setText(title);
        titleView.setTextSize(20);
        titleView.setTypeface(null, Typeface.BOLD);
        titleView.setTextColor(primary(a));
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleView.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(titleView);

        if (actions != null) {
            for (View act : actions) {
                if (act != null) bar.addView(act);
            }
        }
        return bar;
    }

    interface OnTabListener {
        void onTab(int index);
    }

    static LinearLayout bottomNav(final Context c, String[] labels, int[] iconRes,
                                  int selected, final OnTabListener listener) {
        final LinearLayout nav = new LinearLayout(c);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(surfaceContainer(c));
        nav.setElevation(dp(c, 4));
        nav.setPadding(dp(c, 8), dp(c, 6), dp(c, 8), dp(c, 6));

        final View[] pills = new View[labels.length];
        final TextView[] texts = new TextView[labels.length];
        final ImageView[] icons = new ImageView[labels.length];

        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(c);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            item.setPadding(0, dp(c, 2), 0, dp(c, 2));

            FrameLayout pill = new FrameLayout(c);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(c, 64), dp(c, 32));
            pill.setLayoutParams(plp);
            pills[i] = pill;

            ImageView iv = new ImageView(c);
            iv.setImageResource(iconRes[i]);
            FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(dp(c, 22), dp(c, 22));
            ilp.gravity = Gravity.CENTER;
            iv.setLayoutParams(ilp);
            icons[i] = iv;
            pill.addView(iv);

            TextView tv = new TextView(c);
            tv.setText(labels[i]);
            tv.setTextSize(12);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, dp(c, 2), 0, 0);
            texts[i] = tv;

            item.addView(pill);
            item.addView(tv);
            item.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    updateBottomNav(c, pills, icons, texts, idx);
                    if (listener != null) listener.onTab(idx);
                }
            });
            nav.addView(item);
        }
        updateBottomNav(c, pills, icons, texts, selected);
        return nav;
    }

    private static void updateBottomNav(Context c, View[] pills, ImageView[] icons,
                                        TextView[] texts, int selected) {
        for (int i = 0; i < pills.length; i++) {
            boolean active = i == selected;
            pills[i].setBackground(active
                    ? roundedShape(c, secondaryContainer(c), 16, false)
                    : null);
            icons[i].setImageTintList(ColorStateList.valueOf(
                    active ? onSecondaryContainer(c) : secondary(c)));
            texts[i].setTextColor(active ? primary(c) : secondary(c));
            texts[i].setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        }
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

    /** Difficulty rating text, e.g. "2.8 / 5.0"; empty when unrated. */
    static String difficultyText(float d) {
        if (d < 0f) return "";
        return String.format(Locale.US, "%.1f / 5.0", d);
    }

    /** Semantic difficulty color: easy green, medium blue, hard warm tint. */
    static int difficultyColor(Context c, float d) {
        if (d < 2.0f) return green(c);
        if (d < 3.5f) return blue(c);
        return dark(c) ? Color.rgb(255, 179, 146) : Color.rgb(160, 52, 18);
    }

    /** Compact difficulty pill, or null when the book is unrated. */
    static TextView difficultyBadge(Context c, float d, int sp) {
        String text = difficultyText(d);
        if (text.isEmpty()) return null;
        TextView tv = new TextView(c);
        tv.setText("Difficulty " + text);
        tv.setTextSize(sp);
        tv.setTextColor(difficultyColor(c, d));
        tv.setTypeface(null, Typeface.BOLD);
        tv.setSingleLine(true);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tv.setPadding(dp(c, 8), dp(c, 3), dp(c, 8), dp(c, 3));
        tv.setBackground(roundedShape(c, surfaceContainerHigh(c), 8, true));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 3);
        lp.bottomMargin = dp(c, 3);
        tv.setLayoutParams(lp);
        return tv;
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
        b.setBackground(rippleSurface(c, Color.TRANSPARENT, 20, false));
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

    static ImageView coverView(final Context c, Library.BookInfo book, int wDp, int hDp) {
        ImageView iv = new ImageView(c);
        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(dp(c, wDp), dp(c, hDp));
        lp.rightMargin = dp(c, 12);
        iv.setLayoutParams(lp);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setAdjustViewBounds(false);
        final float radius = dp(c, 10);
        iv.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        iv.setClipToOutline(true);
        Bitmap bm = cover(book);
        if (bm != null) {
            iv.setImageBitmap(bm);
        } else {
            iv.setBackgroundColor(surfaceContainerHigh(c));
            iv.setScaleType(ImageView.ScaleType.CENTER);
            iv.setImageResource(android.R.drawable.ic_menu_gallery);
            iv.setImageTintList(ColorStateList.valueOf(faint(c)));
        }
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
            box.setPadding(dp(c, 10), dp(c, 10), dp(c, 10), dp(c, 12));
            box.setMinimumHeight(dp(c, 310));
            box.setBackground(rippleSurface(c, surfaceContainer(c), 14, true));
            ImageView iv = coverView(c, book, 140, 190);
            LinearLayout.LayoutParams ilp =
                    new LinearLayout.LayoutParams(dp(c, 140), dp(c, 190));
            ilp.gravity = Gravity.CENTER_HORIZONTAL;
            ilp.bottomMargin = dp(c, 6);
            iv.setLayoutParams(ilp);
            box.addView(iv);
            TextView title = label(c, book.title, 13, primary(c), true);
            title.setLines(2);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            box.addView(title);
            TextView diffGrid = difficultyBadge(c, book.difficulty, 9);
            if (diffGrid != null) box.addView(diffGrid);
            TextView stats = label(c, sub, 10, secondary(c), false);
            stats.setMaxLines(3);
            stats.setEllipsize(android.text.TextUtils.TruncateAt.END);
            box.addView(stats);
            if (!covText.isEmpty()) {
                TextView cv = label(c, covText, 10, green(c), false);
                box.addView(cv);
            }
            return box;
        }

        int imageW = mode == MODE_CARD ? 84 : 52;
        int imageH = mode == MODE_CARD ? 116 : 72;
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(c, 12), dp(c, 12), dp(c, 12), dp(c, 12));
        row.setBackground(rippleSurface(c, surfaceContainer(c), 14, true));
        row.addView(coverView(c, book, imageW, imageH));
        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView title = label(c, book.title, mode == MODE_CARD ? 16 : 15,
                primary(c), true);
        title.setMaxLines(2);
        texts.addView(title);
        TextView diff = difficultyBadge(c, book.difficulty, 10);
        if (diff != null) texts.addView(diff);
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
        final int[] selected = {state == KnownWords.MATURE ? 2 : state == KnownWords.YOUNG ? 1 : 0};

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundedShape(a, surfaceContainerHigh(a), 24, false));
        int p = dp(a, 20);
        box.setPadding(p, dp(a, 18), p, dp(a, 14));

        TextView title = label(a, word, 20, primary(a), true);
        title.setPadding(dp(a, 4), 0, dp(a, 4), dp(a, 8));
        box.addView(title);

        TextView info = label(a, message.toString(), 14, primary(a), false);
        info.setPadding(dp(a, 4), 0, dp(a, 4), dp(a, 8));
        android.widget.ScrollView scroller = new android.widget.ScrollView(a);
        scroller.addView(info);
        int scrollH = Math.min(dp(a, 300),
                a.getResources().getDisplayMetrics().heightPixels * 40 / 100);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, scrollH);
        box.addView(scroller, slp);

        final TextView[] chips = new TextView[states.length];
        LinearLayout stateRow = new LinearLayout(a);
        stateRow.setOrientation(LinearLayout.HORIZONTAL);
        stateRow.setPadding(0, dp(a, 8), 0, dp(a, 8));
        final Runnable refreshChips = new Runnable() {
            @Override public void run() {
                for (int i = 0; i < chips.length; i++) {
                    boolean active = i == selected[0];
                    chips[i].setTextColor(active ? onSecondaryContainer(a) : primary(a));
                    chips[i].setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
                    chips[i].setBackground(rippleSurface(a,
                            active ? secondaryContainer(a) : Color.TRANSPARENT, 18, !active));
                }
            }
        };
        for (int i = 0; i < states.length; i++) {
            final int idx = i;
            TextView chip = new TextView(a);
            chip.setText(states[i]);
            chip.setTextSize(13);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(a, 8), dp(a, 10), dp(a, 8), dp(a, 10));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) clp.leftMargin = dp(a, 8);
            chip.setLayoutParams(clp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    selected[0] = idx;
                    refreshChips.run();
                }
            });
            chips[i] = chip;
            stateRow.addView(chip);
        }
        refreshChips.run();
        box.addView(stateRow);

        LinearLayout buttons = new LinearLayout(a);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.END);
        final AlertDialog dlg = new AlertDialog.Builder(a).setView(box).create();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }
        Button jisho = tonalButton(a, "Jisho", new View.OnClickListener() {
            @Override public void onClick(View v) {
                dlg.dismiss();
                try {
                    a.startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://jisho.org/search/" + Uri.encode(word))));
                } catch (Exception e) {
                    Toast.makeText(a, "No browser available", Toast.LENGTH_SHORT).show();
                }
            }
        });
        Button close = outlinedButton(a, "Close", new View.OnClickListener() {
            @Override public void onClick(View v) { dlg.dismiss(); }
        });
        Button save = filledButton(a, "Save state", new View.OnClickListener() {
            @Override public void onClick(View v) {
                int sel = selected[0];
                int newState = sel == 2 ? KnownWords.MATURE : sel == 1 ? KnownWords.YOUNG : KnownWords.UNKNOWN;
                KnownWords.setManual(a, word, newState);
                Library.invalidateCoverage(a);
                if (onChange != null) onChange.run();
                Toast.makeText(a, "Saved: " + states[sel], Toast.LENGTH_SHORT).show();
                dlg.dismiss();
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = dp(a, 6);
        buttons.addView(jisho);
        buttons.addView(close, blp);
        buttons.addView(save, blp);
        box.addView(buttons);
        dlg.show();
    }

    static class M3Slider extends View {
        interface ProgressListener {
            void onProgress(int progress);
        }

        private int max = 100;
        private int progress;
        private boolean dragging;
        private ProgressListener listener;
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackRect = new RectF();
        private final RectF activeRect = new RectF();

        M3Slider(Context c) {
            super(c);
            trackPaint.setColor(surfaceContainerHigh(c));
            activePaint.setColor(m3Primary(c));
            thumbPaint.setColor(m3Primary(c));
            setBackground(null);
        }

        void setMax(int value) {
            max = Math.max(1, value);
            invalidate();
        }

        void setProgress(int value) {
            progress = Math.max(0, Math.min(max, value));
            invalidate();
        }

        int getProgress() {
            return progress;
        }

        void setOnProgressListener(ProgressListener l) {
            listener = l;
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int w = resolveSize(dp(getContext(), 180), widthSpec);
            int h = resolveSize(dp(getContext(), 40), heightSpec);
            setMeasuredDimension(w, h);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float h = dp(getContext(), dragging ? 6 : 4);
            float thumbR = dp(getContext(), dragging ? 11 : 10);
            float cy = getHeight() / 2f;
            float x0 = thumbR + dp(getContext(), 2);
            float x1 = getWidth() - thumbR - dp(getContext(), 2);
            if (x1 <= x0) return;
            float thumbX = x0 + (x1 - x0) * (progress / (float) max);

            trackRect.set(x0, cy - h / 2f, x1, cy + h / 2f);
            canvas.drawRoundRect(trackRect, h / 2f, h / 2f, trackPaint);
            if (thumbX > x0 + 0.5f) {
                activeRect.set(x0, cy - h / 2f, thumbX, cy + h / 2f);
                canvas.drawRoundRect(activeRect, h / 2f, h / 2f, activePaint);
            }
            canvas.drawCircle(thumbX, cy, thumbR, thumbPaint);
        }

        private void updateFromTouch(MotionEvent e) {
            float thumbR = dp(getContext(), 10);
            float x0 = thumbR + dp(getContext(), 2);
            float x1 = getWidth() - thumbR - dp(getContext(), 2);
            if (x1 <= x0) return;
            float t = (e.getX() - x0) / (x1 - x0);
            t = Math.max(0f, Math.min(1f, t));
            int next = Math.round(t * max);
            if (next != progress) {
                progress = next;
                if (listener != null) listener.onProgress(progress);
                invalidate();
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!isEnabled()) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    dragging = true;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    updateFromTouch(e);
                    invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    updateFromTouch(e);
                    return true;
                case MotionEvent.ACTION_UP:
                    dragging = false;
                    updateFromTouch(e);
                    performClick();
                    invalidate();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    invalidate();
                    return true;
                default:
                    return super.onTouchEvent(e);
            }
        }

        @Override public boolean performClick() {
            return super.performClick();
        }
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
