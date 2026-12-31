package app.ultrazoom.sr;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;

/** Theme, bilingual strings and the DSLR-style custom widgets. */
final class Ui {
    static boolean it, dark = true;
    static int bg, panel, line, led, ledDim, text, textDim;
    static float d = 1;
    static final Typeface MONO = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD);

    static void init(Context c) {
        SharedPreferences p = prefs(c);
        int lang = p.getInt("lang", 0);
        it = lang == 1 || (lang == 0 && "it".equals(Locale.getDefault().getLanguage()));
        dark = p.getInt("theme", 0) == 0;
        d = c.getResources().getDisplayMetrics().density;
        if (dark) { bg = 0xFF000000; panel = 0xFF0F0F10; line = 0xFF2C2C2E; led = 0xFFFF2B1C; ledDim = 0xFF6A1D16; text = 0xFFE8E8E8; textDim = 0xFF8C8C8C; }
        else { bg = 0xFFECE9E4; panel = 0xFFDDD9D2; line = 0xFFB5B0A8; led = 0xFFD21F12; ledDim = 0xFFB98F8A; text = 0xFF1B1B1B; textDim = 0xFF6B6B6B; }
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("uz", Context.MODE_PRIVATE); }

    static String s(String en, String ita) { return it ? ita : en; }

    static int dp(float v) { return Math.round(v * d); }

    /** Push button with an optional LED and a small caption above the value. */
    static class LedButton extends View {
        String caption = "", value = "";
        boolean on, showLed = true, enabledLook = true;
        float valueSize = 13;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        LedButton(Context c, String caption, String value) {
            super(c); this.caption = caption; this.value = value; setClickable(true);
        }

        void set(String v, boolean on) { if (!v.equals(value) || on != this.on) { value = v; this.on = on; invalidate(); } }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), m = dp(2);
            r.set(m, m, w - m, h - m);
            p.setStyle(Paint.Style.FILL); p.setColor(isPressed() ? line : panel); p.clearShadowLayer();
            c.drawRoundRect(r, dp(5), dp(5), p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(dp(1)); p.setColor(on ? led : line);
            c.drawRoundRect(r, dp(5), dp(5), p);
            p.setStyle(Paint.Style.FILL); p.setTypeface(MONO); p.setTextAlign(Paint.Align.CENTER);
            boolean two = caption.length() > 0 && value.length() > 0;
            if (caption.length() > 0) {
                p.setTextSize(dp(two ? 9 : 11)); p.setColor(two ? textDim : (on ? led : text));
                if (!two && on && dark) p.setShadowLayer(dp(5), 0, 0, led);
                c.drawText(caption, w / 2, two ? h * 0.36f : h / 2 + dp(4), p);
                p.clearShadowLayer();
            }
            if (value.length() > 0) {
                p.setTextSize(dp(valueSize)); p.setColor(!enabledLook ? textDim : on ? led : text);
                if (on && dark) p.setShadowLayer(dp(6), 0, 0, led);
                float ts = p.measureText(value);
                if (ts > w - dp(8)) p.setTextSize(dp(valueSize) * (w - dp(8)) / ts);
                c.drawText(value, w / 2, two ? h * 0.80f : h / 2 + dp(5), p);
                p.clearShadowLayer();
            }
            if (showLed && !two) {
                p.setColor(on ? led : ledDim);
                if (on && dark) p.setShadowLayer(dp(4), 0, 0, led);
                c.drawCircle(w - dp(9), dp(9), dp(2.5f), p); p.clearShadowLayer();
            }
        }

        @Override protected void drawableStateChanged() { super.drawableStateChanged(); invalidate(); }
    }

    /** Horizontal ruler dial: drag to pick one of a list of values. */
    static class Dial extends View {
        interface Listener { void onPick(int index, boolean fromUser); }
        String[] labels = new String[]{""};
        int index;
        Listener listener;
        private float downX, startPos, pos; // pos = fractional index
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float step;

        Dial(Context c) { super(c); step = dp(46); }

        void setItems(String[] l, int idx) { labels = l; index = Math.max(0, Math.min(l.length - 1, idx)); pos = index; invalidate(); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: downX = e.getX(); startPos = pos; getParent().requestDisallowInterceptTouchEvent(true); return true;
                case MotionEvent.ACTION_MOVE: {
                    pos = Math.max(0, Math.min(labels.length - 1, startPos - (e.getX() - downX) / step));
                    int ni = Math.round(pos);
                    if (ni != index) { index = ni; performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); if (listener != null) listener.onPick(index, true); }
                    invalidate(); return true;
                }
                case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL: {
                    if (Math.abs(e.getX() - downX) < dp(6) && e.getActionMasked() == MotionEvent.ACTION_UP) { // tap: step towards the tapped side
                        int ni = Math.max(0, Math.min(labels.length - 1, index + (e.getX() > getWidth() / 2f ? 1 : -1)));
                        if (ni != index) { index = ni; if (listener != null) listener.onPick(index, true); }
                    }
                    pos = index; invalidate(); return true;
                }
            }
            return super.onTouchEvent(e);
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), cx = w / 2;
            p.setStyle(Paint.Style.FILL); p.setColor(panel); c.drawRect(0, 0, w, h, p);
            p.setColor(line); c.drawRect(0, 0, w, dp(1), p); c.drawRect(0, h - dp(1), w, h, p);
            p.setTypeface(MONO); p.setTextAlign(Paint.Align.CENTER);
            int a = Math.max(0, (int) (pos - cx / step) - 1), b = Math.min(labels.length - 1, (int) (pos + cx / step) + 1);
            for (int i = a; i <= b; i++) {
                float x = cx + (i - pos) * step;
                boolean sel = i == index;
                p.setColor(sel ? led : textDim); p.setStrokeWidth(dp(sel ? 2 : 1));
                c.drawLine(x, h - dp(sel ? 12 : 8), x, h - dp(2), p);
                if (i < labels.length - 1) { p.setStrokeWidth(dp(1)); p.setColor(line); c.drawLine(x + step / 2, h - dp(5), x + step / 2, h - dp(2), p); }
                p.setColor(sel ? led : text); p.setTextSize(dp(sel ? 15 : 11));
                if (sel && dark) p.setShadowLayer(dp(6), 0, 0, led);
                c.drawText(labels[i], x, h * 0.52f, p); p.clearShadowLayer();
            }
            p.setColor(led); p.setStrokeWidth(dp(1));
            c.drawLine(cx, 0, cx, dp(5), p);
        }
    }

    /** Shutter release: ring + red core; shows progress while working. */
    static class Shutter extends View {
        int state; // 0 idle, 1 capturing, 2 processing, 3 recording
        float progress;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        Shutter(Context c) { super(c); setClickable(true); }

        void set(int st, float pr) { state = st; progress = pr; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), R = Math.min(w, h) / 2 - dp(4);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(dp(3)); p.setColor(dark ? 0xFFDDDDDD : 0xFF333333); p.clearShadowLayer();
            c.drawCircle(w / 2, h / 2, R, p);
            if (state != 0 && state != 3) {
                p.setColor(led); p.setStrokeWidth(dp(4)); r.set(w / 2 - R, h / 2 - R, w / 2 + R, h / 2 + R);
                c.drawArc(r, -90, 360 * Math.max(0.02f, progress), false, p);
            }
            p.setStyle(Paint.Style.FILL);
            p.setColor(state == 2 ? ledDim : led);
            if (dark && state != 2) p.setShadowLayer(dp(8), 0, 0, led);
            float rr = (isPressed() ? 0.72f : 0.8f) * R;
            if (state == 3 || state == 1) { r.set(w / 2 - rr * 0.5f, h / 2 - rr * 0.5f, w / 2 + rr * 0.5f, h / 2 + rr * 0.5f); c.drawRoundRect(r, dp(5), dp(5), p); }
            else c.drawCircle(w / 2, h / 2, rr, p);
            p.clearShadowLayer();
        }

        @Override protected void drawableStateChanged() { super.drawableStateChanged(); invalidate(); }
    }

    /** Preview overlay: grid, focus peaking, histogram, focus box, capture ROI, messages. */
    static class Overlay extends View {
        boolean grid, hist; Bitmap peak; int[] histo; float extraZoom = 1;
        RectF focusBox; boolean focusOk; RectF roi; String msg = "", big = ""; float progress = -1;
        Bitmap live; float liveZoom = 1; float[] marks;   // live processed preview (motion magnification); guidance targets (normalised x,y pairs, first = next)
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Rect src = new Rect(); private final RectF dst = new RectF();

        Overlay(Context c) { super(c); }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (live != null) {
                dst.set(0, 0, w, h); p.setFilterBitmap(true); Rect sr = null;
                if (liveZoom > 1.01f) { int bw = live.getWidth(), bh = live.getHeight(), cw = Math.max(2, Math.round(bw / liveZoom)), ch = Math.max(2, Math.round(bh / liveZoom)); src.set((bw - cw) / 2, (bh - ch) / 2, (bw + cw) / 2, (bh + ch) / 2); sr = src; }
                c.drawBitmap(live, sr, dst, p);
            }
            if (marks != null) {
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(dp(2)); p.setColor(0xFFFFFFFF); c.drawCircle(w / 2, h / 2, dp(16), p);
                for (int i = marks.length - 2; i >= 0; i -= 2) {
                    float mx = Math.max(dp(14), Math.min(w - dp(14), marks[i] * w)), my = Math.max(dp(14), Math.min(h - dp(14), marks[i + 1] * h));
                    p.setStyle(i == 0 ? Paint.Style.FILL : Paint.Style.STROKE); p.setColor(i == 0 ? 0xFFFF2B1C : 0x99FFFFFF); c.drawCircle(mx, my, dp(i == 0 ? 11 : 7), p);
                }
                p.setStyle(Paint.Style.FILL);
            }
            if (peak != null) {
                float sw = peak.getWidth() / extraZoom, sh = peak.getHeight() / extraZoom;
                src.set(Math.round((peak.getWidth() - sw) / 2), Math.round((peak.getHeight() - sh) / 2), Math.round((peak.getWidth() + sw) / 2), Math.round((peak.getHeight() + sh) / 2));
                dst.set(0, 0, w, h); p.setFilterBitmap(false); c.drawBitmap(peak, src, dst, p);
            }
            p.setStyle(Paint.Style.STROKE); p.clearShadowLayer();
            if (grid) {
                p.setColor(0x66FFFFFF); p.setStrokeWidth(dp(0.7f));
                c.drawLine(w / 3, 0, w / 3, h, p); c.drawLine(2 * w / 3, 0, 2 * w / 3, h, p);
                c.drawLine(0, h / 3, w, h / 3, p); c.drawLine(0, 2 * h / 3, w, 2 * h / 3, p);
                p.setColor(0xAAFF2B1C); c.drawLine(w / 2 - dp(8), h / 2, w / 2 + dp(8), h / 2, p); c.drawLine(w / 2, h / 2 - dp(8), w / 2, h / 2 + dp(8), p);
            }
            if (roi != null) { p.setColor(0xCCFF2B1C); p.setStrokeWidth(dp(1.2f)); c.drawRect(roi.left * w, roi.top * h, roi.right * w, roi.bottom * h, p); }
            if (focusBox != null) {
                p.setColor(focusOk ? 0xFF35E06A : 0xFFFFFFFF); p.setStrokeWidth(dp(1.5f));
                c.drawRect(focusBox.left * w, focusBox.top * h, focusBox.right * w, focusBox.bottom * h, p);
            }
            p.setStyle(Paint.Style.FILL);
            if (hist && histo != null) {
                float hw = dp(96), hh = dp(44), x0 = w - hw - dp(8), y0 = dp(8);
                p.setColor(0x88000000); c.drawRect(x0 - dp(2), y0 - dp(2), x0 + hw + dp(2), y0 + hh + dp(2), p);
                int mx = 1; for (int v : histo) mx = Math.max(mx, v);
                p.setColor(0xDDFFFFFF); float bw = hw / histo.length;
                for (int i = 0; i < histo.length; i++) { float bh = hh * (float) Math.sqrt(histo[i] / (float) mx); c.drawRect(x0 + i * bw, y0 + hh - bh, x0 + (i + 1) * bw, y0 + hh, p); }
                p.setColor(0xFFFF2B1C);
                if (histo[histo.length - 1] > mx / 20) c.drawRect(x0 + hw - dp(3), y0, x0 + hw, y0 + dp(3), p);
            }
            p.setTypeface(MONO); p.setTextAlign(Paint.Align.CENTER);
            if (big.length() > 0) { p.setTextSize(dp(64)); p.setColor(0xFFFF2B1C); p.setShadowLayer(dp(10), 0, 0, 0xFF000000); c.drawText(big, w / 2, h / 2 + dp(22), p); p.clearShadowLayer(); }
            if (msg.length() > 0) {
                p.setTextSize(dp(12));
                String[] ls = msg.split("\n"); float y = h - dp(58) - (ls.length - 1) * dp(16);
                for (String l : ls) {
                    float tw = p.measureText(l); p.setColor(0xAA000000); c.drawRect(w / 2 - tw / 2 - dp(6), y - dp(12), w / 2 + tw / 2 + dp(6), y + dp(4), p);
                    p.setColor(0xFFFFFFFF); c.drawText(l, w / 2, y, p); y += dp(16);
                }
            }
            if (progress >= 0) {
                p.setColor(0xAA000000); c.drawRect(0, h - dp(5), w, h, p);
                p.setColor(0xFFFF2B1C); c.drawRect(0, h - dp(5), w * progress, h, p);
            }
        }
    }
}
