package com.gs8.navtbox;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Лёгкая дизайн-система NavTBox 3.0 (вариант A «Приборная панель»): цвета дня/ночи и простые компоненты
 * на нативных View — карточка, строка настройки, переключатель, сегмент, степпер, статусная карточка.
 * Размеры заданы в «единицах макета» 1920x720 и масштабируются под реальный экран, поэтому вид не
 * зависит от плотности ГУ или проекции бокса.
 */
public class Ui {
    public static final int OK = 0, WARN = 1, ERR = 2, OFF = 3;

    public interface IntCb { void on(int v); }
    public interface BoolCb { boolean on(boolean v); }   // true = принято

    public final Context ctx;
    public final boolean dark;
    public final int bg, rail, card, tx, mut, ok, warn, err, acc, line;
    private final float u;

    public Ui(Context c, boolean dark) {
        ctx = c; this.dark = dark;
        DisplayMetrics m = c.getResources().getDisplayMetrics();
        float w = Math.max(m.widthPixels, m.heightPixels), h = Math.min(m.widthPixels, m.heightPixels);
        u = Math.max(0.5f, Math.min(w / 1920f, h / 720f));
        if (dark) {
            bg = 0xFF0E1116; rail = 0xFF151A21; card = 0xFF1A212A; tx = 0xFFEEF2F6; mut = 0xFF9AA6B5;
            ok = 0xFF34D399; warn = 0xFFFBBF24; err = 0xFFF87171; acc = 0xFF38BDF8; line = 0xFF263040;
        } else {
            bg = 0xFFF1F4F8; rail = 0xFFFFFFFF; card = 0xFFFFFFFF; tx = 0xFF10161D; mut = 0xFF5B6877;
            ok = 0xFF059669; warn = 0xFFB45309; err = 0xFFDC2626; acc = 0xFF0284C7; line = 0xFFDDE3EA;
        }
    }

    /** единицы макета -> пиксели */
    public int d(float v) { return Math.round(v * u); }

    public int levelColor(int lvl) { return lvl == OK ? ok : lvl == WARN ? warn : lvl == ERR ? err : mut; }

    public int mix(int c, int base, float a) {
        int r = Math.round(Color.red(c) * a + Color.red(base) * (1 - a));
        int g = Math.round(Color.green(c) * a + Color.green(base) * (1 - a));
        int b = Math.round(Color.blue(c) * a + Color.blue(base) * (1 - a));
        return Color.rgb(r, g, b);
    }

    public GradientDrawable shape(int fill, float radius, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill); g.setCornerRadius(d(radius));
        if (stroke != 0) g.setStroke(Math.max(1, d(1.5f)), stroke);
        return g;
    }

    public TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(ctx);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, d(size));
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setIncludeFontPadding(false);
        return t;
    }

    public LinearLayout vbox() { LinearLayout l = new LinearLayout(ctx); l.setOrientation(LinearLayout.VERTICAL); return l; }
    public LinearLayout hbox() { LinearLayout l = new LinearLayout(ctx); l.setOrientation(LinearLayout.HORIZONTAL); return l; }

    public LinearLayout.LayoutParams lp(int w, int h, float weight) { return new LinearLayout.LayoutParams(w, h, weight); }

    // ------------------------------------------------------------------ группа настроек

    /** Карточка-группа: заголовок + строки. */
    public LinearLayout group(String title) {
        LinearLayout g = vbox();
        g.setBackground(shape(card, 24, line));
        g.setPadding(d(22), d(6), d(22), d(4));
        TextView h = text(title.toUpperCase(), 18, acc, true);
        h.setLetterSpacing(0.06f);
        h.setPadding(0, d(6), 0, d(4));
        g.addView(h);
        return g;
    }

    /** Строка: слева название и подпись, справа элемент управления. */
    public LinearLayout row(LinearLayout parent, String title, String sub, View control) {
        return row(parent, title, sub, null, control);
    }

    /** Маленькая пометка-условие: «Нужен root» (янтарная) или другое условие (синяя). */
    public TextView need(String s, boolean root) {
        int c = root ? warn : acc;
        TextView t = text(s, 15, c, true);
        t.setPadding(d(10), d(3), d(10), d(3));
        t.setBackground(shape(mix(c, card, 0.14f), 10, 0));
        return t;
    }

    /** Фиолетовая метка «Расширенная»: настройка видна только при включённом «Показывать расширенные настройки». */
    public TextView advChip() {
        int c = 0xFF8E5BD6;
        TextView t = text("РАСШИРЕННАЯ", 13, c, true);
        t.setLetterSpacing(0.05f);
        t.setPadding(d(10), d(2), d(10), d(2));
        t.setBackground(shape(mix(c, card, 0.16f), 10, 0));
        return t;
    }

    /** Строка с пометкой условий (root, Vector, прошивка) под подписью; need — по одной на условие, null — без пометок. */
    public LinearLayout row(LinearLayout parent, String title, String sub, View[] needs, View control) {
        LinearLayout r = hbox();
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(d(60));
        r.setPadding(0, d(5), 0, d(5));
        LinearLayout left = vbox();
        TextView t = text(title, 21, tx, false);
        left.addView(t);
        if (sub != null && !sub.isEmpty()) {
            TextView s = text(sub, 15, mut, false);
            s.setPadding(0, d(2), 0, 0);
            left.addView(s);
        }
        if (needs != null && needs.length > 0) {
            LinearLayout nb = hbox();
            nb.setPadding(0, d(4), 0, 0);
            for (View n : needs) {
                LinearLayout.LayoutParams np = lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0);
                np.rightMargin = d(8);
                nb.addView(n, np);
            }
            left.addView(nb);
        }
        // сегмент из трёх и больше кнопок не помещается рядом с текстом: ставим его под название на всю ширину строки
        boolean stacked = control instanceof Segment && ((Segment) control).count() >= 3;
        if (stacked) {
            r.setOrientation(LinearLayout.VERTICAL);
            r.setGravity(Gravity.LEFT);
            r.addView(left, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0));
            LinearLayout.LayoutParams cp = lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0);
            cp.topMargin = d(6);
            r.addView(control, cp);
        } else {
            r.addView(left, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (control != null) {
                LinearLayout.LayoutParams cp = lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0);
                cp.leftMargin = d(16);
                r.addView(control, cp);
            }
        }
        // разделитель сверху (кроме первой строки)
        if (parent.getChildCount() > 1) {
            View sep = new View(ctx); sep.setBackgroundColor(line);
            parent.addView(sep, lp(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, d(1)), 0));
        }
        parent.addView(r);
        return r;
    }

    // ------------------------------------------------------------------ переключатель

    public class Toggle extends View {
        private boolean on;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rc = new RectF();
        private final BoolCb cb;
        public Toggle(boolean init, BoolCb cb) {
            super(ctx);
            on = init; this.cb = cb;
            setMinimumWidth(d(76)); setMinimumHeight(d(44));
            setOnClickListener(new OnClickListener() { public void onClick(View v) {
                boolean n = !on;
                if (Toggle.this.cb == null || Toggle.this.cb.on(n)) set(n);
            }});
        }
        public void set(boolean v) { if (on != v) { on = v; invalidate(); } }
        public boolean isOn() { return on; }
        @Override protected void onMeasure(int w, int h) { setMeasuredDimension(d(76), d(44)); }
        @Override protected void onDraw(Canvas c) {
            p.setColor(on ? ok : line);
            rc.set(0, 0, getWidth(), getHeight());
            c.drawRoundRect(rc, getHeight() / 2f, getHeight() / 2f, p);
            p.setColor(on ? 0xFFFFFFFF : mut);
            float r = d(17), cx = on ? getWidth() - d(22) : d(22);
            c.drawCircle(cx, getHeight() / 2f, r, p);
        }
    }

    public Toggle toggle(boolean init, BoolCb cb) { return new Toggle(init, cb); }

    // ------------------------------------------------------------------ сегмент

    public class Segment extends LinearLayout {
        private final TextView[] items;
        private int sel;
        private final IntCb cb;
        public Segment(String[] labels, int selected, IntCb cb) {
            super(ctx);
            setOrientation(HORIZONTAL);
            setBackground(shape(bg, 20, 0));
            setPadding(d(4), d(4), d(4), d(4));
            this.cb = cb; sel = selected;
            items = new TextView[labels.length];
            for (int i = 0; i < labels.length; i++) {
                final int idx = i;
                TextView t = text(labels[i], 19, mut, false);
                t.setGravity(Gravity.CENTER);
                t.setMinHeight(d(44));
                t.setSingleLine(true);   // подпись кнопки в одну строку: иначе при нехватке места кнопки «разъезжаются»
                t.setPadding(d(14), 0, d(14), 0);
                t.setOnClickListener(new OnClickListener() { public void onClick(View v) {
                    set(idx);
                    if (Segment.this.cb != null) Segment.this.cb.on(idx);
                }});
                items[i] = t;
                addView(t);
            }
            paint();
        }
        public void set(int i) { sel = i; paint(); }
        public int count() { return items.length; }
        private void paint() {
            for (int i = 0; i < items.length; i++) {
                boolean on = i == sel;
                items[i].setBackground(on ? shape(acc, 16, 0) : null);
                items[i].setTextColor(on ? 0xFFFFFFFF : mut);
            }
        }
    }

    public Segment segment(String[] labels, int selected, IntCb cb) { return new Segment(labels, selected, cb); }

    // ------------------------------------------------------------------ степпер

    public static class Stepper {
        public LinearLayout view;
        public TextView value;
    }

    public Stepper stepper(String valueText, final Runnable minus, final Runnable plus) {
        Stepper s = new Stepper();
        s.view = hbox();
        s.view.setGravity(Gravity.CENTER_VERTICAL);
        s.view.setBackground(shape(bg, 20, 0));
        s.view.setPadding(d(4), d(4), d(4), d(4));
        s.value = text(valueText, 21, tx, true);
        s.value.setGravity(Gravity.CENTER);
        s.value.setMinWidth(d(110));
        s.view.addView(stepBtn("−", minus));
        s.view.addView(s.value);
        s.view.addView(stepBtn("+", plus));
        return s;
    }

    private TextView stepBtn(String label, final Runnable r) {
        TextView b = text(label, 30, tx, true);
        b.setGravity(Gravity.CENTER);
        b.setMinWidth(d(64)); b.setMinHeight(d(50));
        b.setBackground(shape(card, 16, line));
        b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { r.run(); }});
        return b;
    }

    // ------------------------------------------------------------------ кнопки

    public TextView button(String label, boolean primary, final Runnable r) {
        TextView b = text(label, 20, primary ? 0xFFFFFFFF : tx, false);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(d(56));
        b.setPadding(d(22), 0, d(22), 0);
        b.setBackground(primary ? shape(acc, 18, 0) : shape(bg, 18, line));
        b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { r.run(); }});
        return b;
    }

    /** Метка-статус (✓ / ! / текст) справа в строке. */
    public TextView tag(String s, int lvl) {
        TextView t = text(s, 18, levelColor(lvl), true);
        t.setPadding(d(14), d(8), d(14), d(8));
        t.setBackground(shape(mix(levelColor(lvl), card, 0.16f), 14, 0));
        return t;
    }

    // ------------------------------------------------------------------ статусная карточка

    public static class StatCard {
        public LinearLayout view;
        public TextView title, dot, value, unit, sub;
    }

    public StatCard statCard(String title) {
        StatCard c = new StatCard();
        c.view = vbox();
        c.view.setBackground(shape(card, 24, line));
        c.view.setPadding(d(18), d(12), d(18), d(12));
        LinearLayout h = hbox();
        c.title = text(title, 17, mut, false);
        c.dot = text("●", 18, mut, false);
        h.addView(c.title, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        h.addView(c.dot);
        c.view.addView(h);
        LinearLayout v = hbox();
        v.setGravity(Gravity.BOTTOM);
        c.value = text("—", 30, tx, true);
        c.unit = text("", 18, mut, false);
        c.unit.setPadding(d(8), 0, 0, d(3));
        v.addView(c.value); v.addView(c.unit);
        LinearLayout.LayoutParams vp = lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0);
        vp.topMargin = d(4); vp.bottomMargin = d(2);
        v.setGravity(Gravity.CENTER_VERTICAL);
        c.view.addView(v, vp);
        c.sub = text("", 16, mut, false);
        c.view.addView(c.sub);
        return c;
    }

    public void setStat(StatCard c, int lvl, String value, String unit, String sub) {
        c.dot.setTextColor(levelColor(lvl));
        c.value.setText(value);
        c.value.setTextColor(lvl == ERR ? err : lvl == WARN ? warn : tx);
        c.unit.setText(unit == null ? "" : unit);
        c.sub.setText(sub == null ? "" : sub);
    }
}
