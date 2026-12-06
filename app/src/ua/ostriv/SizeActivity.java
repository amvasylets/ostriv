package ua.ostriv;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * «Розмір і положення»: повзунки, усе вгорі змінюється одразу.
 * Острів (за замовчуванням) або свій рядок стану (--es mode bar): годинник, мережа, батарея.
 */
public class SizeActivity extends Activity {
    private static final int BG = 0xFF111318, CARD = 0xFF1C1E24, DIV = 0xFF2A2D35, TXT = 0xFFF2F2F5, SUB = 0xFFA3A7B3, ACC = 0xFF8AB4F8;

    /** Повзунок: ключ налаштування, назва, межі; signed — показувати «+» і «−». */
    private static final class Spec {
        final String key, title;
        final int min, max;
        final boolean signed;
        Spec(String key, String title, int min, int max, boolean signed) {
            this.key = key; this.title = title; this.min = min; this.max = max; this.signed = signed;
        }
    }

    private final List<Spec> specs = new ArrayList<>();
    private final List<SeekBar> bars = new ArrayList<>();
    private boolean barMode;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        barMode = "bar".equals(getIntent().getStringExtra("mode"));
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        final LinearLayout list = Ui.col(this);
        final int pad = dp(16);
        sv.addView(list);
        sv.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets ins) {
                Insets bars = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                // зверху лишаємо місце, щоб острів і рядок стану було добре видно
                list.setPadding(pad, bars.top + dp(40), pad, bars.bottom + pad);
                return ins;
            }
        });
        setContentView(sv);

        TextView t = text(barMode ? "Рядок стану: розмір і положення" : "Розмір і положення", 26, TXT, true);
        t.setPadding(dp(8), 0, dp(8), 0);
        list.addView(t);
        TextView s = text(barMode
                ? "Годинник, мережа й батарея вгорі змінюються одразу, поки рухаєш повзунки. Розмір — висота в dp."
                : "Острів угорі (з синьою рамкою) змінюється одразу, поки рухаєш повзунки.", 14, SUB, false);
        s.setPadding(dp(8), dp(6), dp(8), 0);
        list.addView(s);

        if (barMode) {
            card(list, "Годинник", new Spec[]{
                    new Spec(Prefs.SB_CLOCK_SIZE, "Розмір", 10, 32, false),
                    new Spec(Prefs.SB_CLOCK_X, "Відступ від лівого краю", 0, 80, false),
                    new Spec(Prefs.SB_CLOCK_Y, "Вгору / вниз", -12, 12, true)});
            card(list, "Мережа (Wi-Fi або 4G)", new Spec[]{
                    new Spec(Prefs.SB_NET_SIZE, "Розмір", 10, 32, false),
                    new Spec(Prefs.SB_NET_GAP, "Відстань до батареї", 0, 40, false)});
            card(list, "Батарея", new Spec[]{
                    new Spec(Prefs.SB_BAT_SIZE, "Розмір", 10, 32, false),
                    new Spec(Prefs.SB_BAT_X, "Відступ від правого краю", 0, 80, false),
                    new Spec(Prefs.SB_BAT_Y, "Вгору / вниз", -12, 12, true)});
        } else {
            card(list, null, new Spec[]{
                    new Spec(Prefs.SIZE_W, "Ширина", 80, 300, false),
                    new Spec(Prefs.SIZE_TOP, "Верхній край", -20, 20, true),
                    new Spec(Prefs.SIZE_BOTTOM, "Нижній край", -20, 20, true),
                    new Spec(Prefs.SIZE_X, "Зсув вліво / вправо", -60, 60, true)});
        }

        LinearLayout btns = Ui.row(this);
        Button done = button("Готово", true);
        done.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { finish(); } });
        Button reset = button("Скинути", false);
        reset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                for (int i = 0; i < specs.size(); i++) {
                    Spec sp = specs.get(i);
                    Prefs.put(SizeActivity.this, sp.key, Prefs.defInt(sp.key));
                    bars.get(i).setProgress(Prefs.defInt(sp.key) - sp.min);
                }
            }
        });
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(0, dp(48), 1);
        btns.addView(done, bl);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(0, dp(48), 1);
        rl.leftMargin = dp(10);
        btns.addView(reset, rl);
        LinearLayout.LayoutParams btl = Ui.matchWrap();
        btl.topMargin = dp(18);
        list.addView(btns, btl);

        TextView n = text(barMode
                ? "Що закриває острів, те на цей час ховається — лише воно, решта лишається на місці."
                : "Розгорнутий острів і плеєр підлаштовуються самі. Таблетки з текстом стають ширшими, лише коли текст інакше не вміщається.",
                13, SUB, false);
        n.setPadding(dp(8), dp(14), dp(8), 0);
        list.addView(n);
    }

    @Override protected void onResume() {
        super.onResume();
        IslandService s = IslandService.inst;
        if (s != null) s.preview(true);
    }

    @Override protected void onPause() {
        IslandService s = IslandService.inst;
        if (s != null) s.preview(false);
        super.onPause();
    }

    private void card(LinearLayout list, String title, Spec[] ss) {
        if (title != null) {
            TextView h = text(title, 13, ACC, true);
            h.setPadding(dp(8), 0, dp(8), 0);
            LinearLayout.LayoutParams hl = Ui.matchWrap();
            hl.topMargin = dp(20);
            list.addView(h, hl);
        }
        LinearLayout card = Ui.col(this);
        card.setBackground(Ui.round(CARD, dp(24)));
        card.setPadding(0, dp(6), 0, dp(6));
        for (int i = 0; i < ss.length; i++) {
            if (i > 0) {
                View line = new View(this);
                line.setBackgroundColor(DIV);
                card.addView(line, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1) / 2)));
            }
            card.addView(slider(ss[i]));
        }
        LinearLayout.LayoutParams cl = Ui.matchWrap();
        cl.topMargin = dp(title != null ? 8 : 18);
        list.addView(card, cl);
    }

    private View slider(final Spec sp) {
        LinearLayout c = Ui.col(this);
        c.setPadding(dp(18), dp(14), dp(18), dp(10));
        LinearLayout head = Ui.row(this);
        head.addView(text(sp.title, 16, TXT, false), Ui.weight(1));
        final TextView val = text("", 16, ACC, true);
        head.addView(val);
        c.addView(head);
        SeekBar sb = new SeekBar(this);
        sb.setMax(sp.max - sp.min);
        sb.setProgress(Prefs.i(this, sp.key) - sp.min);
        sb.setProgressTintList(ColorStateList.valueOf(ACC));
        sb.setThumbTintList(ColorStateList.valueOf(ACC));
        sb.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF3A3D45));
        sb.setContentDescription(sp.title);
        val.setText(label(sp, Prefs.i(this, sp.key)));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                int v = p + sp.min;
                val.setText(label(sp, v));
                if (user) Prefs.put(SizeActivity.this, sp.key, v);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        specs.add(sp);
        bars.add(sb);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36));
        sl.topMargin = dp(4);
        c.addView(sb, sl);
        return c;
    }

    private static String label(Spec sp, int v) {
        if (!sp.signed) return String.valueOf(v);
        return v > 0 ? "+" + v : v < 0 ? "−" + (-v) : "0";
    }

    private Button button(String s, boolean main) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(main ? 0xFF0B1B33 : TXT);
        b.setBackground(Ui.round(main ? ACC : CARD, dp(24)));
        b.setStateListAnimator(null);
        return b;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = Ui.text(this, s, sp, color, bold);
        t.setIncludeFontPadding(true);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        return t;
    }

    private int dp(float v) { return Ui.dp(this, v); }
}
