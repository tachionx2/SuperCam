package app.ultrazoom.sr;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.WindowManager;

import app.ultrazoom.sr.core.Pano;

/** Interactive 360 degree viewer for equirectangular photos: drag to look around, pinch to zoom. */
public class PanoActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private int[] eq; private int ew, eh; private float yaw, pitch, fov = 1.3f; private Bitmap frame; private volatile int gen; private View v;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(0xFF000000); getWindow().setNavigationBarColor(0xFF000000);
        final ScaleGestureDetector sg = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) { fov = Math.max(0.35f, Math.min(2.0f, fov / d.getScaleFactor())); render(true); return true; }
        });
        v = new View(this) {
            final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG); final RectF dst = new RectF(); float lx, ly; boolean multi;
            @Override protected void onDraw(Canvas c) {
                c.drawColor(0xFF000000);
                if (frame != null) { dst.set(0, 0, getWidth(), getHeight()); c.drawBitmap(frame, null, dst, p); }
                else { p.setColor(0xFFFFFFFF); p.setTextSize(Ui.dp(13)); p.setTextAlign(Paint.Align.CENTER); c.drawText(eq == null ? Ui.s("No 360 photo yet", "Nessuna foto 360 disponibile") : "…", getWidth() / 2f, getHeight() / 2f, p); }
            }
            @Override public boolean onTouchEvent(MotionEvent e) {
                sg.onTouchEvent(e);
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: lx = e.getX(); ly = e.getY(); multi = false; break;
                    case MotionEvent.ACTION_POINTER_DOWN: multi = true; break;
                    case MotionEvent.ACTION_MOVE: if (multi || e.getPointerCount() > 1) break;
                        float k = fov / Math.max(1, getHeight()); yaw -= (e.getX() - lx) * k; pitch = Math.max(-1.5f, Math.min(1.5f, pitch + (e.getY() - ly) * k)); lx = e.getX(); ly = e.getY(); render(true); break;
                    case MotionEvent.ACTION_UP: render(false); break;
                }
                return true;
            }
            @Override protected void onSizeChanged(int w, int h, int ow, int oh) { render(false); }
        };
        setContentView(v);
        final String path = getIntent().getStringExtra("path");
        new Thread(new Runnable() { public void run() {
            try {
                BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true; BitmapFactory.decodeFile(path, o);
                o.inJustDecodeBounds = false; o.inSampleSize = 1; while (o.outWidth / o.inSampleSize > 4200) o.inSampleSize *= 2;
                Bitmap bm = BitmapFactory.decodeFile(path, o);
                if (bm != null) { int w = bm.getWidth(), h = bm.getHeight(); int[] px = new int[w * h]; bm.getPixels(px, 0, w, 0, 0, w, h); bm.recycle(); ew = w; eh = h; eq = px; }
            } catch (Throwable t) { /* shown as empty */ }
            ui.post(new Runnable() { public void run() { v.invalidate(); render(false); } });
        } }).start();
    }

    private void render(final boolean fast) {
        if (eq == null || v.getWidth() == 0) return;
        final int g = ++gen; final float ya = yaw, pi = pitch, fo = fov;
        float sc = Math.min(1f, (fast ? 420f : 900f) / Math.max(v.getWidth(), v.getHeight()));
        final int W = Math.max(2, Math.round(v.getWidth() * sc)), H = Math.max(2, Math.round(v.getHeight() * sc));
        new Thread(new Runnable() { public void run() {
            try {
                int[] out = new int[W * H];
                Pano.view(eq, ew, eh, ya, pi, fo, out, W, H);
                final Bitmap b = Bitmap.createBitmap(out, W, H, Bitmap.Config.ARGB_8888);
                ui.post(new Runnable() { public void run() { if (g == gen || fast) { frame = b; v.invalidate(); } if (fast && g == gen) render(false); } });
            } catch (Throwable t) { /* superseded */ }
        } }).start();
    }
}
