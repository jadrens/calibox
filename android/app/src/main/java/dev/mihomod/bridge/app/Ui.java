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

    static int color(Context context, int res) { return context.getColor(res); }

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

    static LinearLayout card(Context context) {
        LinearLayout card = vertical(context);
        int pad = dp(context, 16);
        card.setPadding(pad, pad, pad, pad);
        card.setBackground(rounded(color(context, R.color.app_surface), dp(context, 18)));
        return card;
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
        view.setMinHeight(dp(context, 40));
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
        view.setBackground(ripple(context, rounded(color(context, background), dp(context, 20)),
                dp(context, 20)));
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

    static Switch switchRow(Context context, String value) {
        Switch view = new Switch(context);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        view.setTextColor(color(context, R.color.app_on_surface));
        view.setMinHeight(dp(context, 44));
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

    interface SegmentListener {
        void onSelected(String value);
    }

    /** Segmented control: a few options, one tap to pick. */
    static final class Segmented extends LinearLayout {
        private final List<TextView> items = new ArrayList<>();
        private final List<String> values = new ArrayList<>();
        private String selected;
        private SegmentListener listener;

        Segmented(Context context) {
            super(context);
            setOrientation(HORIZONTAL);
            int pad = dp(context, 3);
            setPadding(pad, pad, pad, pad);
            setBackground(rounded(color(context, R.color.app_surface_variant), dp(context, 14)));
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
                item.setMinHeight(dp(getContext(), 34));
                item.setPadding(dp(getContext(), 8), 0, dp(getContext(), 8), 0);
                item.setOnClickListener(v -> {
                    if (!isEnabled()) return;
                    select(value);
                    if (listener != null) listener.onSelected(value);
                });
                addView(item, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                items.add(item);
                values.add(value);
            }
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

        private void render() {
            Context context = getContext();
            for (int i = 0; i < items.size(); i++) {
                TextView item = items.get(i);
                boolean active = values.get(i).equalsIgnoreCase(selected == null ? "" : selected);
                item.setTextColor(color(context,
                        active ? R.color.app_on_primary : R.color.app_on_surface_variant));
                item.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                item.setBackground(active
                        ? rounded(color(context, R.color.app_primary), dp(context, 11)) : null);
            }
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
}
