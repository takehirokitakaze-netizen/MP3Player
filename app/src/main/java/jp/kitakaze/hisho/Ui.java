package jp.kitakaze.hisho;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 画面部品。大きな文字とボタンだけで組む。 */
final class Ui {
    final Context c;
    final boolean dark;
    final int bg, card, text, sub, accent, onAccent, late;

    Ui(Context c) {
        this.c = c;
        dark = (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        bg = dark ? 0xFF14181C : 0xFFF2F4F3;
        card = dark ? 0xFF20272D : 0xFFFFFFFF;
        text = dark ? 0xFFF1F4F5 : 0xFF17212B;
        sub = dark ? 0xFFA9B5BD : 0xFF56636E;
        accent = dark ? 0xFF6CC5A4 : 0xFF14694F;
        onAccent = dark ? 0xFF0B2A20 : 0xFFFFFFFF;
        late = dark ? 0xFFFF9C8A : 0xFFB3311B;
    }

    int dp(float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    TextView label(String s, float size, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    TextView button(String s, int fill, int color, View.OnClickListener l) {
        TextView t = label(s, 18, color, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(56));
        t.setPadding(dp(14), dp(8), dp(14), dp(8));
        t.setBackground(ripple(fill, 14));
        t.setOnClickListener(l);
        return t;
    }

    RippleDrawable ripple(int fill, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radius));
        return new RippleDrawable(ColorStateList.valueOf(0x33888888), g, null);
    }

    LinearLayout box(boolean vertical) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        return l;
    }

    LinearLayout.LayoutParams wide(float top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(top);
        return p;
    }

    LinearLayout.LayoutParams share(float left) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        p.leftMargin = dp(left);
        return p;
    }
}
