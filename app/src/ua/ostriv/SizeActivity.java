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

/** «Розмір і положення»: повзунки, острів угорі змінюється одразу (з синьою рамкою). */
public class SizeActivity extends Activity {
    private static final int BG = 0xFF111318, CARD = 0xFF1C1E24, DIV = 0xFF2A2D35, TXT = 0xFFF2F2F5, SUB = 0xFFA3A7B3, ACC = 0xFF8AB4F8;

    private final SeekBar[] bars = new SeekBar[4];
    private static final String[] KEYS = {Prefs.SIZE_W, Prefs.SIZE_TOP, Prefs.SIZE_BOTTOM, Prefs.SIZE_X};
    private static final String[] TITLES = {"Ширина", "Верхній край", "Нижній край", "Зсув вліво / вправо"};
    private static final int[] MIN = {80, -20, -20, -60}, MAX = {300, 20, 20, 60};

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        final LinearLayout list = Ui.col(this);
        final int pad = dp(16);
        sv.addView(list);
        sv.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets ins) {
                Insets bars = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                // зверху лишаємо місце, щоб острів було добре видно
                list.setPadding(pad, bars.top + dp(40), pad, bars.bottom + pad);
                return ins;
            }
        });
        setContentView(sv);

        TextView t = text("Розмір і положення", 26, TXT, true);
        t.setPadding(dp(8), 0, dp(8), 0);
        list.addView(t);
        TextView s = text("Острів угорі (з синьою рамкою) змінюється одразу, поки рухаєш повзунки.", 14, SUB, false);
        s.setPadding(dp(8), dp(6), dp(8), 0);
        list.addView(s);

        LinearLayout card = Ui.col(this);
        card.setBackground(Ui.round(CARD, dp(24)));
        card.setPadding(0, dp(6), 0, dp(6));
        for (int i = 0; i < 4; i++) {
            if (i > 0) {
                View line = new View(this);
                line.setBackgroundColor(DIV);
                card.addView(line, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1) / 2)));
            }
            card.addView(slider(i));
        }
        LinearLayout.LayoutParams cl = Ui.matchWrap();
        cl.topMargin = dp(18);
        list.addView(card, cl);

        LinearLayout btns = Ui.row(this);
        Button done = button("Готово", true);
        done.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { finish(); } });
        Button reset = button("Скинути", false);
        reset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Prefs.put(SizeActivity.this, Prefs.SIZE_W, Prefs.DEF_W);
                for (int i = 1; i < 4; i++) Prefs.put(SizeActivity.this, KEYS[i], 0);
                for (int i = 0; i < 4; i++) bars[i].setProgress(Prefs.i(SizeActivity.this, KEYS[i]) - MIN[i]);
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

        TextView n = text("Розгорнутий острів і плеєр підлаштовуються самі. Таблетки з текстом стають ширшими, лише коли текст інакше не вміщається.", 13, SUB, false);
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

    private View slider(final int i) {
        LinearLayout c = Ui.col(this);
        c.setPadding(dp(18), dp(14), dp(18), dp(10));
        LinearLayout head = Ui.row(this);
        head.addView(text(TITLES[i], 16, TXT, false), Ui.weight(1));
        final TextView val = text("", 16, ACC, true);
        head.addView(val);
        c.addView(head);
        SeekBar sb = new SeekBar(this);
        sb.setMax(MAX[i] - MIN[i]);
        sb.setProgress(Prefs.i(this, KEYS[i]) - MIN[i]);
        sb.setProgressTintList(ColorStateList.valueOf(ACC));
        sb.setThumbTintList(ColorStateList.valueOf(ACC));
        sb.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF3A3D45));
        sb.setContentDescription(TITLES[i]);
        val.setText(label(i, Prefs.i(this, KEYS[i])));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                int v = p + MIN[i];
                val.setText(label(i, v));
                if (user) Prefs.put(SizeActivity.this, KEYS[i], v);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        bars[i] = sb;
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36));
        sl.topMargin = dp(4);
        c.addView(sb, sl);
        return c;
    }

    private static String label(int i, int v) {
        if (i == 0) return String.valueOf(v);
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
