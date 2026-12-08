package dev.mihomod.bridge.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import dev.mihomod.bridge.R;

/** Small view factory so the pages can be built in code without AndroidX. */
final class Ui {
    private Ui() {}

    static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics()));
    }

    static int color(Context context, int res) { return Theme.color(context, res); }

    static GradientDrawable rounded(int color, float radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(radius);
        return shape;
    }

    static Drawable ripple(Context context, Drawable content, float radius) {
        return new RippleDrawable(ColorStateList.valueOf(color(context, R.color.app_ripple)),
                content, rounded(0xFFFFFFFF, radius));
    }

    static void clickable(View view, float radiusDp) {
        Drawable background = view.getBackground();
        view.setBackground(ripple(view.getContext(), background,
                dp(view.getContext(), radiusDp)));
        view.setClickable(true);
        view.setFocusable(true);
    }

    static LinearLayout vertical(Context context) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    static LinearLayout horizontal(Context context) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    static final float CARD_RADIUS = 28;

    static LinearLayout card(Context context) {
        LinearLayout card = vertical(context);
        int pad = dp(context, 20);
        card.setPadding(pad, dp(context, 18), pad, dp(context, 20));
        card.setBackground(rounded(color(context, R.color.app_surface), dp(context, CARD_RADIUS)));
        elevate(card, 1);
        return card;
    }

    /** Soft shadow that follows the rounded background, like FlClash's e1 surface. */
    static void elevate(View view, float dp) {
        view.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
        view.setElevation(dp(view.getContext(), dp));
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            view.setOutlineAmbientShadowColor(0x33000000);
            view.setOutlineSpotShadowColor(0x40000000);
        }
    }

    /**
     * Elastic press: the view sinks a little under the finger and springs back on release.
     * Clicks still go through, since the listener never consumes the event.
     */
    // The listener only animates and never consumes the event, so performClick still runs.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    static <T extends View> T press(T view) {
        view.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    if (!v.isEnabled()) break;
                    v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(110)
                            .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
                    break;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    v.animate().scaleX(1f).scaleY(1f).setDuration(320)
                            .setInterpolator(new android.view.animation.OvershootInterpolator(3f)).start();
                    break;
                default:
                    break;
            }
            return false;
        });
        return view;
    }

    /** Cards of a page rise in one after another, as LibChecker and FlClash lists do. */
    static void stagger(ViewGroup column) {
        int shown = 0;
        for (int i = 0; i < column.getChildCount(); i++) {
            View child = column.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE) continue;
            child.animate().cancel();
            child.setAlpha(0f);
            child.setTranslationY(dp(column.getContext(), 24));
            child.animate().alpha(1f).translationY(0).setStartDelay(Math.min(shown, 6) * 45L)
                    .setDuration(340).setInterpolator(new android.view.animation.DecelerateInterpolator(2f))
                    .withEndAction(() -> child.animate().setStartDelay(0)).start();
            shown++;
        }
    }

    /** Big tabular figure with a small, quiet unit: "12.4 MB/s" → 12.4 large, MB/s small. */
    static CharSequence figure(Context context, String value) {
        int space = value.lastIndexOf(' ');
        if (space <= 0) return value;
        android.text.SpannableString text = new android.text.SpannableString(value);
        text.setSpan(new android.text.style.RelativeSizeSpan(0.5f), space, value.length(), 0);
        text.setSpan(new android.text.style.ForegroundColorSpan(
                color(context, R.color.app_on_surface_variant)), space, value.length(), 0);
        return text;
    }

    /** Height and fade animation for showing or hiding a block inside a card. */
    static void expand(View view, boolean open) {
        view.animate().cancel();
        Object running = view.getTag(R.id.ui_height_animator);
        if (running instanceof android.animation.Animator) ((android.animation.Animator) running).cancel();
        ViewGroup.LayoutParams params = view.getLayoutParams();
        int from = view.getVisibility() == View.VISIBLE ? view.getHeight() : 0;
        int to = 0;
        if (open) {
            View parent = (View) view.getParent();
            int width = parent == null ? 0 : parent.getWidth() - parent.getPaddingLeft() - parent.getPaddingRight();
            view.measure(View.MeasureSpec.makeMeasureSpec(Math.max(width, 0), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            to = view.getMeasuredHeight();
            view.setVisibility(View.VISIBLE);
        }
        android.animation.ValueAnimator animator = android.animation.ValueAnimator.ofInt(from, to);
        animator.setDuration(open ? 300 : 240);
        animator.setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f));
        animator.addUpdateListener(a -> {
            params.height = (int) a.getAnimatedValue();
            view.setLayoutParams(params);
        });
        view.setAlpha(open ? 0f : 1f);
        view.animate().alpha(open ? 1f : 0f).setDuration(open ? 260 : 160).setStartDelay(open ? 60 : 0).start();
        animator.addListener(new android.animation.AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override public void onAnimationCancel(android.animation.Animator a) { cancelled = true; }

            @Override public void onAnimationEnd(android.animation.Animator a) {
                view.setTag(R.id.ui_height_animator, null);
                if (cancelled) return;
                params.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                view.setLayoutParams(params);
                if (!open) view.setVisibility(View.GONE);
                view.animate().setStartDelay(0);
            }
        });
        view.setTag(R.id.ui_height_animator, animator);
        animator.start();
    }


    /** Card heading: a tonal icon tile followed by the title. */
    static LinearLayout cardTitle(Context context, int iconRes, CharSequence value) {
        LinearLayout row = horizontal(context);
        ImageView icon = icon(context, iconRes, R.color.app_on_primary_container, 40);
        int pad = dp(context, 9);
        icon.setPadding(pad, pad, pad, pad);
        icon.setBackground(rounded(color(context, R.color.app_primary_container), dp(context, 14)));
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(context, 40), dp(context, 40));
        iconParams.rightMargin = dp(context, 14);
        row.addView(icon, iconParams);
        TextView title = title(context, value);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        row.addView(single(title), weight(1));
        row.setPadding(0, 0, 0, dp(context, 4));
        return row;
    }

    /**
     * Folds a card built with {@link #cardTitle} into its heading row. The open state is kept
     * per key, so sections people use stay open across launches.
     */
    static LinearLayout collapsible(Context context, LinearLayout card, String key, boolean openByDefault) {
        View heading = card.getChildAt(0);
        card.removeViewAt(0);
        LinearLayout body = vertical(context);
        while (card.getChildCount() > 0) {
            View child = card.getChildAt(0);
            ViewGroup.LayoutParams params = child.getLayoutParams();
            card.removeViewAt(0);
            if (params instanceof LinearLayout.LayoutParams) body.addView(child, params);
            else body.addView(child);
        }
        LinearLayout header = heading instanceof LinearLayout ? (LinearLayout) heading : horizontal(context);
        if (header != heading) header.addView(heading, weight(1));
        header.setPadding(0, 0, 0, 0);
        ImageView chevron = icon(context, R.drawable.ic_expand, R.color.app_on_surface_variant, 22);
        header.addView(chevron);
        clickable(header, 14);
        int pad = dp(context, 18);
        card.setPadding(pad, dp(context, 14), pad, dp(context, 14));
        card.addView(header, matchWidth());
        body.setPadding(0, dp(context, 8), 0, dp(context, 6));
        card.addView(body, matchWidth());
        android.content.SharedPreferences prefs = Prefs.get(context);
        String pref = Prefs.SECTION_OPEN + key;
        boolean isOpen = prefs.getBoolean(pref, openByDefault);
        body.setVisibility(isOpen ? View.VISIBLE : View.GONE);
        chevron.setRotation(isOpen ? 180 : 0);
        header.setOnClickListener(v -> {
            boolean now = body.getVisibility() != View.VISIBLE || body.getLayoutParams().height == 0;
            expand(body, now);
            chevron.animate().rotation(now ? 180 : 0).setDuration(300)
                    .setInterpolator(new android.view.animation.OvershootInterpolator(1.5f)).start();
            prefs.edit().putBoolean(pref, now).apply();
        });
        return card;
    }

    /** Fades and lifts a view in, used when pages and tabs change. */
    static void enter(View view) { enter(view, 0); }

    /**
     * Material shared-axis entrance: with a direction the page slides in from that side (1 from
     * the right, -1 from the left); without one it rises a little.
     */
    static void enter(View view, int direction) {
        view.animate().cancel();
        view.setAlpha(0f);
        float shift = dp(view.getContext(), 36);
        view.setTranslationX(direction * shift);
        view.setTranslationY(direction == 0 ? dp(view.getContext(), 14) : 0);
        view.animate().alpha(1f).translationX(0).translationY(0).setDuration(300)
                .setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)).start();
    }

    static LinearLayout.LayoutParams cardParams(Context context) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(context, 12);
        return params;
    }

    static LinearLayout.LayoutParams weight(float weight) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
    }

    static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    static LinearLayout.LayoutParams matchWidth() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    static LinearLayout.LayoutParams margins(LinearLayout.LayoutParams params, Context context,
            float left, float top, float right, float bottom) {
        params.setMargins(dp(context, left), dp(context, top), dp(context, right),
                dp(context, bottom));
        return params;
    }

    static TextView text(Context context, CharSequence value, float sp, int colorRes) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color(context, colorRes));
        return view;
    }

    static TextView title(Context context, CharSequence value) {
        TextView view = text(context, value, 16, R.color.app_on_surface);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    static TextView label(Context context, CharSequence value) {
        TextView view = text(context, value, 12, R.color.app_on_surface_variant);
        view.setPadding(0, dp(context, 10), 0, dp(context, 4));
        return view;
    }

    static TextView body(Context context, CharSequence value) {
        return text(context, value, 14, R.color.app_on_surface);
    }

    static TextView mono(Context context, CharSequence value, float sp) {
        TextView view = text(context, value, sp, R.color.app_on_surface);
        view.setTypeface(Typeface.MONOSPACE);
        return view;
    }

    static TextView single(TextView view) {
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    static TextView chip(Context context, String value, int textColor, int backgroundColor) {
        TextView view = text(context, value, 11, R.color.app_on_surface);
        view.setTextColor(textColor);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        int h = dp(context, 7);
        int v = dp(context, 2);
        view.setPadding(h, v, h, v);
        view.setBackground(rounded(backgroundColor, dp(context, 8)));
        view.setSingleLine(true);
        return view;
    }

    /** Filled button for the main action, tonal for the rest. */
    static TextView button(Context context, String value, boolean primary) {
        TextView view = text(context, value, 14, R.color.app_on_surface);
        view.setClickable(true);
        view.setFocusable(true);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setGravity(Gravity.CENTER);
        view.setSingleLine(true);
        view.setMinHeight(dp(context, 48));
        press(view);
        int h = dp(context, 16);
        view.setPadding(h, 0, h, 0);
        view.setTag(primary ? BUTTON_PRIMARY : BUTTON_TONAL);
        styleButton(view, true);
        return view;
    }

    private static final String BUTTON_PRIMARY = "button-primary";
    private static final String BUTTON_TONAL = "button-tonal";

    // A faded filled button still reads as the strongest action, so disabled buttons go grey.
    private static void styleButton(TextView view, boolean enabled) {
        Context context = view.getContext();
        boolean primary = BUTTON_PRIMARY.equals(view.getTag());
        int background = !enabled ? R.color.app_surface_variant
                : primary ? R.color.app_primary : R.color.app_primary_container;
        int text = !enabled ? R.color.app_on_surface_variant
                : primary ? R.color.app_on_primary : R.color.app_on_primary_container;
        view.setTextColor(color(context, text));
        view.setBackground(ripple(context, rounded(color(context, background), dp(context, 24)),
                dp(context, 24)));
    }

    static void setEnabled(View view, boolean enabled) {
        view.setEnabled(enabled);
        if (BUTTON_PRIMARY.equals(view.getTag()) || BUTTON_TONAL.equals(view.getTag())) {
            styleButton((TextView) view, enabled);
            view.setAlpha(enabled ? 1f : 0.7f);
        } else {
            view.setAlpha(enabled ? 1f : 0.45f);
        }
    }

    static ImageView icon(Context context, int drawable, int colorRes, float sizeDp) {
        ImageView view = new ImageView(context);
        view.setImageResource(drawable);
        view.setImageTintList(ColorStateList.valueOf(color(context, colorRes)));
        int size = dp(context, sizeDp);
        view.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        return view;
    }

    /** Round icon button with ripple, used in toolbars and list rows. */
    static ImageView iconButton(Context context, int drawable, String description) {
        ImageView view = icon(context, drawable, R.color.app_on_surface_variant, 40);
        int pad = dp(context, 9);
        view.setPadding(pad, pad, pad, pad);
        view.setContentDescription(description);
        view.setBackground(rounded(0x00000000, dp(context, 20)));
        clickable(view, 20);
        return view;
    }

    static EditText input(Context context, String hint, boolean numeric) {
        EditText view = new EditText(context);
        view.setHint(hint);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        view.setTextColor(color(context, R.color.app_on_surface));
        view.setHintTextColor(color(context, R.color.app_on_surface_variant));
        view.setSingleLine(true);
        view.setInputType(numeric ? InputType.TYPE_CLASS_NUMBER
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        int h = dp(context, 12);
        int v = dp(context, 8);
        view.setPadding(h, v, h, v);
        view.setBackground(rounded(color(context, R.color.app_surface_variant), dp(context, 12)));
        return view;
    }

    interface QueryListener {
        void onQuery(String text);
    }

    /** Pill search field with leading search icon, focus ring, and one-tap clear button. */
    static final class SearchBar extends LinearLayout {
        final EditText input;
        private final ImageView icon;
        private final ImageView clear;
        private final GradientDrawable shape;
        private QueryListener listener;

        SearchBar(Context context, String hint) {
            super(context);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(context, 44));
            setPadding(dp(context, 14), 0, dp(context, 6), 0);

            shape = rounded(color(context, R.color.app_surface_variant), dp(context, 22));
            setBackground(shape);

            icon = Ui.icon(context, R.drawable.ic_search, R.color.app_on_surface_variant, 18);
            LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(
                    dp(context, 18), dp(context, 18));
            iconParams.rightMargin = dp(context, 10);
            addView(icon, iconParams);

            input = new EditText(context);
            input.setHint(hint);
            input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            input.setTextColor(color(context, R.color.app_on_surface));
            input.setHintTextColor(color(context, R.color.app_on_surface_variant));
            input.setSingleLine(true);
            input.setBackground(null);
            input.setPadding(0, dp(context, 10), 0, dp(context, 10));
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
            input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
            addView(input, weight(1));

            clear = Ui.icon(context, R.drawable.ic_close, R.color.app_on_surface_variant, 32);
            int pad = dp(context, 7);
            clear.setPadding(pad, pad, pad, pad);
            clear.setContentDescription(context.getString(R.string.apps_clear));
            clear.setBackground(rounded(0x00000000, dp(context, 16)));
            clickable(clear, 16);
            clear.setVisibility(GONE);
            clear.setOnClickListener(v -> {
                input.setText("");
                input.requestFocus();
            });
            addView(clear);

            setOnClickListener(v -> {
                input.requestFocus();
                android.view.inputmethod.InputMethodManager imm =
                        (android.view.inputmethod.InputMethodManager) context.getSystemService(
                                Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(input, 0);
            });

            input.setOnFocusChangeListener((v, hasFocus) -> updateState(hasFocus));
            input.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                        || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                    input.clearFocus();
                    android.view.inputmethod.InputMethodManager imm =
                            (android.view.inputmethod.InputMethodManager) context.getSystemService(
                                    Context.INPUT_METHOD_SERVICE);
                    if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
                    return true;
                }
                return false;
            });
            input.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}

                @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}

                @Override public void afterTextChanged(android.text.Editable s) {
                    String text = s.toString();
                    clear.setVisibility(text.isEmpty() ? GONE : VISIBLE);
                    updateState(input.hasFocus());
                    if (listener != null) listener.onQuery(text);
                }
            });
        }

        SearchBar listener(QueryListener value) {
            listener = value;
            return this;
        }

        String text() {
            return input.getText().toString();
        }

        private void updateState(boolean focused) {
            Context context = getContext();
            boolean active = focused || input.length() > 0;
            shape.setStroke(focused ? Math.max(2, dp(context, 1.5f)) : 0,
                    color(context, R.color.app_primary));
            icon.setImageTintList(ColorStateList.valueOf(color(context,
                    active ? R.color.app_primary : R.color.app_on_surface_variant)));
        }
    }

    static Switch switchRow(Context context, String value) {
        Switch view = new Switch(context);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        view.setTextColor(color(context, R.color.app_on_surface));
        view.setMinHeight(dp(context, 44));
        // The framework switch takes colorAccent from the theme, which a chosen accent can't change.
        int[][] states = {{android.R.attr.state_checked}, {}};
        int primary = color(context, R.color.app_primary);
        view.setThumbTintList(new ColorStateList(states,
                new int[]{primary, color(context, R.color.app_on_surface_variant)}));
        view.setTrackTintList(new ColorStateList(states,
                new int[]{primary & 0x00FFFFFF | 0x80000000, color(context, R.color.app_surface_variant)}));
        return view;
    }

    /** Wraps a row of buttons with equal widths and gaps. */
    static LinearLayout buttonRow(Context context, View... buttons) {
        LinearLayout row = horizontal(context);
        for (int i = 0; i < buttons.length; i++) {
            LinearLayout.LayoutParams params = weight(1);
            if (i > 0) params.leftMargin = dp(context, 8);
            row.addView(buttons[i], params);
        }
        return row;
    }

    /**
     * Single-choice list: one row per option, the chosen one tinted and ticked. Unlike
     * {@link Segmented} it has room for any number of options and long names.
     */
    static LinearLayout choices(Context context, String[] values, String[] labels, String selected,
            SegmentListener listener) {
        LinearLayout list = vertical(context);
        for (int i = 0; i < values.length; i++) {
            String value = values[i];
            boolean chosen = value.equals(selected);
            LinearLayout row = horizontal(context);
            row.setMinimumHeight(dp(context, 48));
            int pad = dp(context, 14);
            row.setPadding(pad, 0, dp(context, 10), 0);
            row.setBackground(rounded(chosen ? color(context, R.color.app_primary_container) : 0,
                    dp(context, 16)));
            clickable(row, 16);
            press(row);
            TextView label = single(text(context, labels[i], 15, chosen
                    ? R.color.app_on_primary_container : R.color.app_on_surface));
            if (chosen) label.setTypeface(Typeface.DEFAULT_BOLD);
            row.addView(label, weight(1));
            ImageView check = icon(context, R.drawable.ic_check, R.color.app_on_primary_container, 20);
            check.setVisibility(chosen ? View.VISIBLE : View.INVISIBLE);
            row.addView(check);
            row.setContentDescription(labels[i]);
            row.setSelected(chosen);
            row.setOnClickListener(v -> {
                if (!value.equals(selected)) listener.onSelected(value);
            });
            LinearLayout.LayoutParams params = matchWidth();
            if (i > 0) params.topMargin = dp(context, 4);
            list.addView(row, params);
        }
        return list;
    }

    /**
     * An icon that carries the state (tick, warning, error, waiting) followed by short text, so
     * the state reads at a glance instead of from a sentence.
     */
    static final class StatusLine extends LinearLayout {
        final ImageView icon;
        final TextView text;

        StatusLine(Context context) { this(context, 13); }

        StatusLine(Context context, float sp) {
            super(context);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            int size = dp(context, sp + 4);
            icon = new ImageView(context);
            addView(icon, margins(new LinearLayout.LayoutParams(size, size), context, 0, 0, 8, 0));
            text = single(Ui.text(context, "", sp, R.color.app_on_surface_variant));
            addView(text, weight(1));
        }

        /** iconRes 0 hides the icon; the text keeps the muted colour unless textColorRes is set. */
        StatusLine set(int iconRes, int colorRes, CharSequence value) {
            return set(iconRes, colorRes, value, R.color.app_on_surface_variant);
        }

        StatusLine set(int iconRes, int colorRes, CharSequence value, int textColorRes) {
            icon.setVisibility(iconRes == 0 ? GONE : VISIBLE);
            if (iconRes != 0) {
                icon.setImageResource(iconRes);
                icon.setImageTintList(ColorStateList.valueOf(color(getContext(), colorRes)));
            }
            text.setText(value);
            text.setTextColor(color(getContext(), textColorRes));
            return this;
        }
    }

    interface SegmentListener {
        void onSelected(String value);
    }

    /**
     * Segmented control: a few options, one tap to pick. The highlight slides between options
     * with a little overshoot instead of jumping, like FlClash's connected buttons.
     */
    static final class Segmented extends LinearLayout {
        private final List<TextView> items = new ArrayList<>();
        private final List<String> values = new ArrayList<>();
        private final android.graphics.Paint indicatorPaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF indicator = new android.graphics.RectF();
        private float left = -1;
        private float right = -1;
        private android.animation.ValueAnimator slide;
        private String selected;
        private SegmentListener listener;

        Segmented(Context context) {
            super(context);
            setOrientation(HORIZONTAL);
            int pad = dp(context, 4);
            setPadding(pad, pad, pad, pad);
            setBackground(rounded(color(context, R.color.app_surface_variant), dp(context, 18)));
            indicatorPaint.setColor(color(context, R.color.app_primary));
            setWillNotDraw(false);
        }

        Segmented options(String[] newValues, String[] labels) {
            removeAllViews();
            items.clear();
            values.clear();
            for (int i = 0; i < newValues.length; i++) {
                final String value = newValues[i];
                TextView item = text(getContext(), labels[i], 13, R.color.app_on_surface_variant);
                item.setGravity(Gravity.CENTER);
                item.setSingleLine(true);
                item.setEllipsize(TextUtils.TruncateAt.END);
                item.setMinHeight(dp(getContext(), 38));
                item.setPadding(dp(getContext(), 8), 0, dp(getContext(), 8), 0);
                item.setOnClickListener(v -> {
                    if (!isEnabled() || value.equals(selected)) return;
                    select(value);
                    if (listener != null) listener.onSelected(value);
                });
                addView(item, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                items.add(item);
                values.add(value);
            }
            left = right = -1;
            render();
            return this;
        }

        Segmented listener(SegmentListener value) {
            listener = value;
            return this;
        }

        void select(String value) {
            selected = value;
            render();
        }

        String selected() { return selected; }

        private int indexOfSelected() {
            for (int i = 0; i < values.size(); i++)
                if (values.get(i).equalsIgnoreCase(selected == null ? "" : selected)) return i;
            return -1;
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            int index = indexOfSelected();
            if (index >= 0 && (left < 0 || changed) && (slide == null || !slide.isRunning())) {
                View item = items.get(index);
                left = item.getLeft();
                right = item.getRight();
            }
        }

        @Override protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            if (indexOfSelected() < 0 || left < 0) return;
            float inset = 0;
            indicator.set(left + inset, getPaddingTop(), right - inset, getHeight() - getPaddingBottom());
            float radius = dp(getContext(), 14);
            canvas.drawRoundRect(indicator, radius, radius, indicatorPaint);
        }

        private void render() {
            Context context = getContext();
            int index = indexOfSelected();
            for (int i = 0; i < items.size(); i++) {
                TextView item = items.get(i);
                boolean active = i == index;
                item.setTextColor(color(context,
                        active ? R.color.app_on_primary : R.color.app_on_surface_variant));
                item.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                item.setBackground(null);
            }
            if (index < 0) {
                left = right = -1;
                invalidate();
                return;
            }
            View target = items.get(index);
            if (left < 0 || target.getWidth() == 0 || !isLaidOut()) {
                // Not laid out yet: onLayout places the highlight without animating.
                left = right = -1;
                requestLayout();
                invalidate();
                return;
            }
            float fromLeft = left;
            float fromRight = right;
            float toLeft = target.getLeft();
            float toRight = target.getRight();
            if (slide != null) slide.cancel();
            slide = android.animation.ValueAnimator.ofFloat(0f, 1f);
            slide.setDuration(380);
            slide.setInterpolator(new android.view.animation.OvershootInterpolator(1.1f));
            slide.addUpdateListener(a -> {
                float f = (float) a.getAnimatedValue();
                left = fromLeft + (toLeft - fromLeft) * f;
                right = fromRight + (toRight - fromRight) * f;
                invalidate();
            });
            slide.start();
        }
    }

    static String bytes(long value) {
        String[] units = {"B", "KB", "MB", "GB", "TB"};
        double amount = Math.max(0, value);
        int unit = 0;
        while (amount >= 1024 && unit < units.length - 1) {
            amount /= 1024;
            unit++;
        }
        return String.format(Locale.ROOT, unit == 0 ? "%.0f %s" : amount >= 100 ? "%.0f %s"
                : "%.1f %s", amount, units[unit]);
    }

    static String rate(long value) { return bytes(value) + "/s"; }

    static String elapsed(Context context, long millis) {
        long seconds = Math.max(0, millis / 1000);
        if (seconds < 60) return context.getString(R.string.elapsed_seconds, seconds);
        if (seconds < 3600) return context.getString(R.string.elapsed_minutes, seconds / 60);
        if (seconds < 86400)
            return context.getString(R.string.elapsed_hours, seconds / 3600, seconds % 3600 / 60);
        return context.getString(R.string.elapsed_days, seconds / 86400, seconds % 86400 / 3600);
    }

    /** Latency colour like the web dashboard: green, yellow, orange, grey for none. */
    static int latencyColor(Context context, int delay) {
        if (delay <= 0) return color(context, R.color.app_on_surface_variant);
        if (delay < 800) return color(context, R.color.app_good);
        if (delay < 1500) return color(context, R.color.app_warn);
        return color(context, R.color.app_bad);
    }

    /** Monospace log box that stays hidden until the first line arrives. */
    static TextView logView(Context context) {
        TextView view = mono(context, "", 11);
        view.setTextColor(color(context, R.color.app_on_surface_variant));
        view.setBackground(rounded(color(context, R.color.app_surface_variant), dp(context, 12)));
        int pad = dp(context, 10);
        view.setPadding(pad, pad, pad, pad);
        view.setTextIsSelectable(true);
        view.setVisibility(View.GONE);
        return view;
    }

    /** Appends a line from any thread. */
    static void appendLog(MainActivity activity, TextView target, String line) {
        activity.main.post(() -> {
            target.setVisibility(View.VISIBLE);
            CharSequence old = target.getText();
            target.setText(old.length() == 0 ? line : old + "\n" + line);
        });
    }
}
