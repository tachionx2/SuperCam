package app.ultrazoom.sr;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;

import org.opencv.core.CvType;
import org.opencv.core.Mat;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Locale;

import app.ultrazoom.sr.d3.MeshIO;
import app.ultrazoom.sr.d3.MeshRender;
import app.ultrazoom.sr.d3.Recon;
import app.ultrazoom.sr.d3.TriMesh;

/**
 * 3D scan: pictures (or a video) taken around a subject become a coloured 3D model. Pick the pictures, press START, look at the
 * model, measure on it, export it. Everything is computed on the phone.
 */
public class Scan3DActivity extends Activity {
    private static final int RC_PHOTOS = 1, RC_VIDEO = 2;
    private static final String[] Q_EN = {"FAST", "NORMAL", "HIGH"}, Q_IT = {"RAPIDA", "NORMALE", "ALTA"};
    /** The last model survives leaving and reopening this screen (same app session). */
    private static TriMesh keepMesh; private static String keepInfo; private static double keepUnit;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SView view; private Ui.LedButton qBtn, kBtn, goBtn, viewBtn, measBtn, expBtn, infoBtn;
    private final ArrayList<Uri> photos = new ArrayList<Uri>(); private final ArrayList<File> frames = new ArrayList<File>();
    private int quality = 1, vmode; private boolean object = true, nativeOk, measuring; private volatile boolean working, cancel;
    private double focalHint, unit;   // unit: metres for one model unit (0 = not calibrated yet)
    private int turn;                 // quarter turns to bring the model upright (from the orientation of the first picture)
    private TriMesh mesh, fine, coarse; private String info = "";
    private String stage = "", detail = ""; private float frac;
    private float yaw, pitch, zoom = 1, panX, panY; private volatile int gen; private Bitmap frame;
    private float[] zbuf; private int zw, zh; private float zyaw, zpitch, zzoom, zpx, zpy;   // z-buffer of the picture on screen, for picking
    private float[] pA, pB;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        getWindow().setStatusBarColor(Ui.bg); getWindow().setNavigationBarColor(Ui.bg);
        quality = Ui.prefs(this).getInt("s3q", 1); object = Ui.prefs(this).getBoolean("s3o", true);
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(Ui.bg);
        LinearLayout top = new LinearLayout(this);
        top.addView(btn("◄", "CAM", new Runnable() { public void run() { onBackPressed(); } }), lp(0, Ui.dp(40), 1));
        top.addView(btn(Ui.s("OPEN", "APRI"), Ui.s("PHOTOS", "FOTO"), new Runnable() { public void run() { pick(RC_PHOTOS); } }), lp(0, Ui.dp(40), 1.3f));
        top.addView(btn(Ui.s("OPEN", "APRI"), "VIDEO", new Runnable() { public void run() { pick(RC_VIDEO); } }), lp(0, Ui.dp(40), 1.3f));
        top.addView(btn("", "?", new Runnable() { public void run() { guide(); } }), lp(0, Ui.dp(40), 0.7f));
        root.addView(top, lp(-1, -2, 0));
        view = new SView(); root.addView(view, lp(-1, 0, 1));
        LinearLayout r1 = new LinearLayout(this);
        qBtn = btn(Ui.s("QUALITY", "QUALITÀ"), "", new Runnable() { public void run() { if (working) return; quality = (quality + 1) % 3; Ui.prefs(Scan3DActivity.this).edit().putInt("s3q", quality).apply(); refresh(); } });
        kBtn = btn(Ui.s("SUBJECT", "SOGGETTO"), "", new Runnable() { public void run() { if (working) return; object = !object; Ui.prefs(Scan3DActivity.this).edit().putBoolean("s3o", object).apply(); refresh(); } });
        goBtn = btn("3D", "", new Runnable() { public void run() { if (working) { cancel = true; detail = Ui.s("stopping…", "arresto…"); view.invalidate(); } else start(); } });
        r1.addView(qBtn, lp(0, Ui.dp(46), 1)); r1.addView(kBtn, lp(0, Ui.dp(46), 1)); r1.addView(goBtn, lp(0, Ui.dp(46), 1.2f));
        root.addView(r1, lp(-1, -2, 0));
        LinearLayout r2 = new LinearLayout(this);
        viewBtn = btn(Ui.s("VIEW", "VISTA"), "", new Runnable() { public void run() { if (mesh == null) return; vmode = (vmode + 1) % 3; refresh(); render(false); } });
        measBtn = btn(Ui.s("MEASURE", "MISURA"), "", new Runnable() { public void run() { if (mesh == null || working) return; measuring = !measuring; pA = pB = null; refresh(); view.invalidate(); } });
        expBtn = btn(Ui.s("EXPORT", "ESPORTA"), "", new Runnable() { public void run() { export(); } });
        infoBtn = btn("INFO", "", new Runnable() { public void run() { if (info.length() > 0) text("INFO", info); } });
        r2.addView(viewBtn, lp(0, Ui.dp(46), 1)); r2.addView(measBtn, lp(0, Ui.dp(46), 1)); r2.addView(expBtn, lp(0, Ui.dp(46), 1)); r2.addView(infoBtn, lp(0, Ui.dp(46), 0.8f));
        root.addView(r2, lp(-1, -2, 0));
        setContentView(root);
        try { Recon.loadNative(); nativeOk = true; } catch (Throwable t) { nativeOk = false; }
        if (keepMesh != null) { info = keepInfo == null ? "" : keepInfo; unit = keepUnit; setMesh(keepMesh); }
        refresh();
    }

    private Ui.LedButton btn(String cap, String val, final Runnable a) {
        Ui.LedButton b = new Ui.LedButton(this, cap, val); b.showLed = false;
        b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { a.run(); } });
        return b;
    }

    private static LinearLayout.LayoutParams lp(int w, int h, float wt) { return new LinearLayout.LayoutParams(w, h, wt); }

    private int sourceCount() { return photos.isEmpty() ? frames.size() : photos.size(); }

    private void refresh() {
        qBtn.set(Ui.it ? Q_IT[quality] : Q_EN[quality], false);
        kBtn.set(object ? Ui.s("OBJECT", "OGGETTO") : Ui.s("SCENE", "SCENA"), false);
        goBtn.caption = working ? "" : "3D"; goBtn.set(working ? "STOP" : Ui.s("START", "AVVIA"), working || (sourceCount() >= 3 && nativeOk && mesh == null));
        viewBtn.set(mesh == null ? "—" : vmode == 0 ? Ui.s("COLOUR", "COLORE") : vmode == 1 ? Ui.s("SHAPE", "FORMA") : Ui.s("FLAT", "PIATTO"), false);
        measBtn.set(mesh == null ? "—" : measuring ? Ui.s("ON", "ATTIVA") : unit > 0 ? Ui.s("READY", "PRONTA") : Ui.s("SET", "TARARE"), measuring);
        expBtn.set(mesh == null ? "—" : "GLB PLY…", false); infoBtn.set(info.length() > 0 ? "≡" : "—", false);
        goBtn.invalidate(); view.invalidate();
    }

    // ------------------------------------------------------------------ sources
    private void pick(int rc) {
        if (working) return;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT); i.addCategory(Intent.CATEGORY_OPENABLE);
        if (rc == RC_PHOTOS) { i.setType("image/*"); i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true); } else i.setType("video/*");
        try { startActivityForResult(i, rc); } catch (Throwable t) { say(String.valueOf(t.getMessage())); }
    }

    @Override protected void onActivityResult(int rc, int res, Intent data) {
        if (res != RESULT_OK || data == null) return;
        if (rc == RC_PHOTOS) {
            photos.clear(); frames.clear(); ClipData cd = data.getClipData();
            if (cd != null) for (int i = 0; i < cd.getItemCount(); i++) { Uri u = cd.getItemAt(i).getUri(); if (u != null) photos.add(u); }
            else if (data.getData() != null) photos.add(data.getData());
            readExif(); dropModel();
            say(photos.size() < 3 ? Ui.s("Pick at least 3 pictures (20-60 work best): keep a finger on the first one, then tap the others", "Scegli almeno 3 foto (meglio 20-60): tieni premuta la prima, poi tocca le altre")
                    : photos.size() + Ui.s(" pictures ready. Press START.", " foto pronte. Premi AVVIA."));
        } else if (rc == RC_VIDEO && data.getData() != null) { photos.clear(); frames.clear(); dropModel(); extract(data.getData()); }
    }

    /** Focal length (as a fraction of the longer side) and orientation from the data of the first picture, when the camera wrote them. */
    private void readExif() {
        focalHint = 0; turn = 0; if (photos.isEmpty()) return;
        double first = exifFocal(photos.get(0)), last = exifFocal(photos.get(photos.size() - 1));
        if (first > 0 && last > 0 && Math.abs(first - last) < 0.03 * first) focalHint = first;
    }

    private double exifFocal(Uri u) {
        InputStream is = null;
        try {
            is = getContentResolver().openInputStream(u); ExifInterface e = new ExifInterface(is);
            if (u.equals(photos.get(0))) { int o = e.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1); turn = o == 6 ? 1 : o == 3 ? 2 : o == 8 ? 3 : 0; }
            int f35 = e.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0); double dz = e.getAttributeDouble(ExifInterface.TAG_DIGITAL_ZOOM_RATIO, 1); if (!(dz >= 1) || dz > 20) dz = 1;
            int w = e.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0), h = e.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0);
            if (w <= 0 || h <= 0) { BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true; InputStream i2 = getContentResolver().openInputStream(u); BitmapFactory.decodeStream(i2, null, o); i2.close(); w = o.outWidth; h = o.outHeight; }
            if (f35 < 10 || f35 > 400 || w <= 0 || h <= 0) return 0;
            return f35 * dz / 43.27 * Math.sqrt((double) w * w + (double) h * h) / Math.max(w, h);   // the 35 mm equivalent refers to the diagonal
        } catch (Throwable t) { return 0; } finally { try { if (is != null) is.close(); } catch (Throwable t) { /* closed */ } }
    }

    /** Take 40 sharp, evenly spaced frames out of a video (the sharper of two candidates for every position). */
    private void extract(final Uri video) {
        working = true; cancel = false; stage = Ui.s("Reading the video", "Lettura del video"); frac = 0; detail = ""; refresh(); keepOn(true);
        new Thread(new Runnable() { public void run() {
            String err = null; final ArrayList<File> out = new ArrayList<File>(); MediaMetadataRetriever mr = new MediaMetadataRetriever();
            try {
                mr.setDataSource(Scan3DActivity.this, video);
                long dur = Long.parseLong(mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)) * 1000L;
                File dir = new File(getCacheDir(), "scan3d"); Store.deleteDir(dir); dir.mkdirs();
                int slots = dur < 4000000L ? 16 : dur < 10000000L ? 28 : 40; long step = dur / slots;
                for (int k = 0; k < slots && !cancel; k++) {
                    Bitmap best = null; double bs = -1;
                    for (int c = 0; c < 2; c++) { Bitmap bm = mr.getScaledFrameAtTime(step * k + step / 4 + c * step / 2, MediaMetadataRetriever.OPTION_CLOSEST, 2000, 2000); if (bm == null) continue; double s = sharp(bm); if (s > bs) { if (best != null) best.recycle(); best = bm; bs = s; } else bm.recycle(); }
                    if (best != null) { File f = new File(dir, String.format(Locale.US, "f_%03d.jpg", k)); FileOutputStream os = new FileOutputStream(f); best.compress(Bitmap.CompressFormat.JPEG, 93, os); os.close(); best.recycle(); out.add(f); }
                    final float fr = (k + 1) / (float) slots; final int n = out.size(); ui.post(new Runnable() { public void run() { frac = fr; detail = n + ""; view.invalidate(); } });
                }
            } catch (Throwable t) { err = String.valueOf(t.getMessage()); }
            try { mr.release(); } catch (Throwable t) { /* released */ }
            final String e = err;
            ui.post(new Runnable() { public void run() {
                working = false; keepOn(false); frames.clear(); if (!cancel) frames.addAll(out); focalHint = 0; turn = 0; stage = "";
                say(cancel ? Ui.s("Stopped", "Interrotto") : e != null ? Ui.s("Video not readable: ", "Video non leggibile: ") + e : frames.size() < 3 ? Ui.s("Too few frames: use a longer video", "Troppo pochi fotogrammi: usa un video più lungo") : frames.size() + Ui.s(" frames ready. Press START.", " fotogrammi pronti. Premi AVVIA."));
            } });
        } }).start();
    }

    /** Sharpness of a picture: mean squared Laplacian of the green channel on a small copy. */
    private static double sharp(Bitmap bm) {
        int w = Math.max(8, bm.getWidth() / 4), h = Math.max(8, bm.getHeight() / 4); Bitmap s = Bitmap.createScaledBitmap(bm, w, h, true); int[] px = new int[w * h]; s.getPixels(px, 0, w, 0, 0, w, h); if (s != bm) s.recycle();
        double a = 0; for (int y = 1; y < h - 1; y++) for (int x = 1; x < w - 1; x++) { int q = y * w + x; int l = 4 * ((px[q] >> 8) & 255) - ((px[q - 1] >> 8) & 255) - ((px[q + 1] >> 8) & 255) - ((px[q - w] >> 8) & 255) - ((px[q + w] >> 8) & 255); a += l * l; }
        return a / (w * h);
    }

    /** Picture i of the current source as an 8-bit BGR matrix, longer side at most maxSide. */
    private Mat load(int i, int maxSide) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
            if (photos.isEmpty()) BitmapFactory.decodeFile(frames.get(i).getPath(), o); else { InputStream is = getContentResolver().openInputStream(photos.get(i)); BitmapFactory.decodeStream(is, null, o); is.close(); }
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            int lng = Math.max(o.outWidth, o.outHeight); o.inJustDecodeBounds = false; o.inSampleSize = 1; while (lng / (o.inSampleSize * 2) >= maxSide) o.inSampleSize *= 2;
            Bitmap bm; if (photos.isEmpty()) bm = BitmapFactory.decodeFile(frames.get(i).getPath(), o); else { InputStream is = getContentResolver().openInputStream(photos.get(i)); bm = BitmapFactory.decodeStream(is, null, o); is.close(); }
            if (bm == null) return null;
            int w = bm.getWidth(), h = bm.getHeight(); double s = maxSide / (double) Math.max(w, h);
            if (s < 1) { Bitmap sm = Bitmap.createScaledBitmap(bm, Math.max(1, (int) Math.round(w * s)), Math.max(1, (int) Math.round(h * s)), true); if (sm != bm) bm.recycle(); bm = sm; w = bm.getWidth(); h = bm.getHeight(); }
            int[] px = new int[w * h]; bm.getPixels(px, 0, w, 0, 0, w, h); bm.recycle(); byte[] bgr = new byte[w * h * 3];
            for (int q = 0, k = 0; q < px.length; q++) { int c = px[q]; bgr[k++] = (byte) c; bgr[k++] = (byte) (c >> 8); bgr[k++] = (byte) (c >> 16); }
            Mat m = new Mat(h, w, CvType.CV_8UC3); m.put(0, 0, bgr); return m;
        } catch (Throwable t) { return null; }
    }

    // ------------------------------------------------------------------ reconstruction
    private void start() {
        if (!nativeOk) { say(Ui.s("3D reconstruction needs a 64-bit ARM phone: not available on this device", "La ricostruzione 3D richiede un telefono ARM a 64 bit: non disponibile su questo dispositivo")); return; }
        final int total = sourceCount();
        if (total < 3) { say(Ui.s("Open at least 3 pictures of the subject, or a video shot around it (see ?)", "Apri almeno 3 foto del soggetto, oppure un video girato attorno (vedi ?)")); return; }
        dropModel(); working = true; cancel = false; stage = ""; frac = 0; detail = ""; refresh(); keepOn(true);
        // use at most 40 / 60 / 80 pictures, evenly chosen
        final int cap = quality == 0 ? 40 : quality == 1 ? 60 : 80, n = Math.min(total, cap); final int[] map = new int[n]; for (int k = 0; k < n; k++) map[k] = (int) ((long) k * total / n);
        final long t0 = System.currentTimeMillis();
        new Thread(new Runnable() { public void run() {
            Recon.Result r = null; int q = quality;
            for (;;) {
                Recon.Params p = new Recon.Params(); p.quality = q; p.object = object; p.focalRel = focalHint;
                r = Recon.run(new Recon.Source() { public int count() { return n; } public Mat load(int i, int maxSide) { return Scan3DActivity.this.load(map[i], maxSide); } },
                        p, new Recon.Progress() {
                            long last;
                            public void step(final String st, final float f, final String d) { long now = System.currentTimeMillis(); if (now - last < 120 && f < 1) return; last = now; ui.post(new Runnable() { public void run() { stage = st; frac = f; detail = d; view.invalidate(); } }); }
                            public boolean cancelled() { return cancel; }
                        });
                if ("memory".equals(r.error) && q > 0 && !cancel) { q--; System.gc(); continue; }   // not enough memory: one quality step lower
                break;
            }
            final Recon.Result res = r; final int usedQ = q; final float secs = (System.currentTimeMillis() - t0) / 1000f;
            if (res.mesh != null && turn != 0) upright(res.mesh, turn);
            ui.post(new Runnable() { public void run() { done(res, n, total, usedQ, secs); } });
        } }).start();
    }

    /** Rotate the model about the viewing axis of the first camera so that "up" in the picture is up in the model. */
    private static void upright(TriMesh m, int quarter) {
        for (int i = 0; i < m.v.length; i += 3) { float x = m.v[i], y = m.v[i + 1]; if (quarter == 1) { m.v[i] = -y; m.v[i + 1] = x; } else if (quarter == 2) { m.v[i] = -x; m.v[i + 1] = -y; } else { m.v[i] = y; m.v[i + 1] = -x; } }
        m.normals();
    }

    private void done(Recon.Result r, int used, int total, int usedQ, float secs) {
        working = false; keepOn(false); stage = "";
        StringBuilder sb = new StringBuilder();
        if (r.mesh != null) {
            float[] b = r.mesh.bounds();
            sb.append(String.format(Locale.US, Ui.s("MODEL\n%d triangles, %d vertices\nPictures used: %d of %d (placed in space: %d)\nPoints matched: %d, alignment error %.2f px\nFocal length: %.3f x longer side%s\nDepth maps: %d\nQuality: %s%s\nTime: %.0f s\n",
                    "MODELLO\n%d triangoli, %d vertici\nFoto usate: %d di %d (collocate nello spazio: %d)\nPunti abbinati: %d, errore di allineamento %.2f px\nFocale: %.3f x lato lungo%s\nMappe di profondità: %d\nQualità: %s%s\nTempo: %.0f s\n"),
                    r.mesh.nt(), r.mesh.nv(), used, total, r.registered, r.points, r.rms, r.focalRel, focalHint > 0 ? Ui.s(" (started from the picture data)", " (partita dai dati della foto)") : Ui.s(" (estimated)", " (stimata)"), r.depthViews,
                    Ui.it ? Q_IT[usedQ] : Q_EN[usedQ], usedQ != quality ? Ui.s(" (lowered: memory)", " (ridotta: memoria)") : "", secs));
            sb.append(String.format(Locale.US, Ui.s("Size (model units): %.2f x %.2f x %.2f\n", "Dimensioni (unità del modello): %.2f x %.2f x %.2f\n"), b[3] - b[0], b[4] - b[1], b[5] - b[2]));
            if (r.registered < used) sb.append(Ui.s("\nSome pictures could not be placed: too little overlap with the others, blur, or a moving subject.\n", "\nAlcune foto non sono state collocate: poca sovrapposizione con le altre, mosso, o soggetto in movimento.\n"));
            info = sb.toString(); unit = 0; setMesh(r.mesh); keepMesh = r.mesh; keepInfo = info; keepUnit = 0;
            say(Ui.s("Done: drag to turn, pinch to zoom, two fingers to move", "Fatto: trascina per ruotare, pizzica per ingrandire, due dita per spostare"));
        } else {
            String e = r.error == null ? "?" : r.error, m;
            if (e.equals("cancelled")) m = Ui.s("Stopped", "Interrotto");
            else if (e.equals("few") || e.equals("unreadable")) m = Ui.s("Pictures not readable or fewer than 3", "Foto non leggibili o meno di 3");
            else if (e.equals("nomatch") || e.equals("noinit")) m = Ui.s("The pictures do not overlap enough: take them closer to each other, moving in small steps around the subject", "Le foto non si sovrappongono abbastanza: scattale più vicine tra loro, spostandoti a piccoli passi attorno al soggetto");
            else if (e.equals("fewcams")) m = Ui.s("Only a few pictures could be linked: more overlap, sharper pictures, a subject with visible texture", "Solo poche foto si sono collegate: serve più sovrapposizione, foto nitide, un soggetto con dettagli visibili");
            else if (e.equals("nodepth") || e.equals("nosurface")) m = Ui.s("Camera positions found, but no surface: the subject is too uniform, shiny or transparent, or the pictures are too far apart", "Posizioni trovate, ma nessuna superficie: soggetto troppo uniforme, lucido o trasparente, oppure foto troppo distanti tra loro");
            else if (e.equals("memory")) m = Ui.s("Not enough memory: use fewer pictures or FAST quality", "Memoria insufficiente: usa meno foto o qualità RAPIDA");
            else if (e.equals("native")) m = Ui.s("3D engine not available on this phone", "Motore 3D non disponibile su questo telefono");
            else m = Ui.s("Error: ", "Errore: ") + e;
            info = m + "\n\n" + r.log; say(m);
        }
        refresh();
    }

    private void dropModel() { mesh = fine = coarse = null; frame = null; zbuf = null; pA = pB = null; measuring = false; keepMesh = null; gen++; refresh(); }

    private void setMesh(TriMesh m) {
        mesh = m; fine = m.limit(260000); fine.normals(); coarse = m.limit(45000); coarse.normals();
        yaw = 0; pitch = 0; zoom = 1; panX = panY = 0; pA = pB = null; refresh(); render(false);
    }

    private void keepOn(boolean on) { if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); }

    private void say(String m) { view.msg = m; view.invalidate(); refresh(); }

    @Override public void onBackPressed() { if (working) { cancel = true; detail = Ui.s("stopping…", "arresto…"); view.invalidate(); return; } super.onBackPressed(); }

    // ------------------------------------------------------------------ viewer
    private void render(final boolean fast) {
        if (mesh == null || view.getWidth() == 0) return;
        final int g = ++gen; final float ya = yaw, pi = pitch, zo = zoom; final int mode = vmode; final TriMesh m = fast ? coarse : fine;
        final float sc = Math.min(1f, (fast ? 380f : 900f) / Math.max(view.getWidth(), view.getHeight()));
        final int W = Math.max(2, Math.round(view.getWidth() * sc)), H = Math.max(2, Math.round(view.getHeight() * sc)); final float px = panX * sc, py = panY * sc;
        new Thread(new Runnable() { public void run() {
            try {
                final int[] out = new int[W * H]; final float[] zb = new float[W * H];
                MeshRender.render(m, out, zb, W, H, ya, pi, zo, px, py, mode, Ui.dark ? 0xFF101010 : 0xFFE8E8E8);
                final Bitmap b = Bitmap.createBitmap(out, W, H, Bitmap.Config.ARGB_8888);
                ui.post(new Runnable() { public void run() {
                    if (mesh == null) return;
                    if (g == gen || fast) { frame = b; if (!fast) { zbuf = zb; zw = W; zh = H; zyaw = ya; zpitch = pi; zzoom = zo; zpx = px; zpy = py; } else zbuf = null; view.invalidate(); }
                    if (fast && g == gen && !view.down) render(false);
                } });
            } catch (Throwable t) { /* superseded or out of memory: the previous picture stays */ }
        } }).start();
    }

    private void tap(float x, float y) {
        if (!measuring || mesh == null || zbuf == null) return;
        float sc = zw / (float) view.getWidth(); float[] X = MeshRender.unproject(fine, zbuf, zw, zh, zyaw, zpitch, zzoom, zpx, zpy, Math.round(x * sc), Math.round(y * sc));
        if (X == null) { say(Ui.s("Tap a point on the model", "Tocca un punto sul modello")); return; }
        if (pA == null || pB != null) { pA = X; pB = null; say(Ui.s("First point set: tap the second one", "Primo punto fissato: tocca il secondo")); return; }
        pB = X; final double d = Math.sqrt((pA[0] - pB[0]) * (pA[0] - pB[0]) + (pA[1] - pB[1]) * (pA[1] - pB[1]) + (pA[2] - pB[2]) * (pA[2] - pB[2]));
        if (unit > 0) { say(Ui.s("Distance: ", "Distanza: ") + len(d * unit)); measBtn.set(len(d * unit), true); }
        else calibrate(d);
    }

    private static String len(double m) { return m >= 1 ? String.format(Locale.US, "%.3f m", m) : m >= 0.01 ? String.format(Locale.US, "%.1f cm", m * 100) : String.format(Locale.US, "%.2f mm", m * 1000); }

    /** Photographs alone give the shape, not the size: one known distance fixes the scale of the whole model. */
    private void calibrate(final double modelDist) {
        final EditText e = new EditText(this); e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL); e.setHint(Ui.s("centimetres", "centimetri"));
        new AlertDialog.Builder(this).setTitle(Ui.s("Real distance between the two points (cm)", "Distanza reale tra i due punti (cm)"))
                .setMessage(Ui.s("Pictures give the shape but not the size. Enter one distance you know (measured with a ruler): from then on every measure and every exported file is in real units.", "Le foto danno la forma ma non la grandezza. Inserisci una distanza che conosci (misurata col metro): da quel momento ogni misura e ogni file esportato è in unità reali."))
                .setView(e).setNegativeButton(Ui.s("Cancel", "Annulla"), null)
                .setPositiveButton("OK", new DialogInterface.OnClickListener() { public void onClick(DialogInterface di, int w) {
                    double cm; try { cm = Double.parseDouble(e.getText().toString().trim().replace(',', '.')); } catch (Throwable t) { cm = 0; }
                    if (!(cm > 0) || !(modelDist > 0)) { say(Ui.s("Value not valid", "Valore non valido")); return; }
                    unit = cm / 100.0 / modelDist; keepUnit = unit; float[] b = mesh.bounds();
                    say(Ui.s("Scale set. Model size: ", "Scala impostata. Dimensioni del modello: ") + len((b[3] - b[0]) * unit) + " x " + len((b[4] - b[1]) * unit) + " x " + len((b[5] - b[2]) * unit));
                } }).show();
    }

    // ------------------------------------------------------------------ export
    private void export() {
        if (mesh == null || working) return;
        final String[] items = {Ui.s("GLB - colour, opens everywhere (phone viewers, Blender, web)", "GLB - a colori, si apre ovunque (visualizzatori del telefono, Blender, web)"),
                Ui.s("PLY - colour, for MeshLab / CloudCompare / Blender", "PLY - a colori, per MeshLab / CloudCompare / Blender"),
                Ui.s("OBJ - colour per vertex", "OBJ - colore per vertice"),
                Ui.s("STL - shape only, for 3D printing (millimetres)", "STL - solo forma, per stampa 3D (millimetri)"),
                Ui.s("All four", "Tutti e quattro")};
        new AlertDialog.Builder(this).setTitle(Ui.s("Export the model", "Esporta il modello") + (unit > 0 ? Ui.s(" (real size)", " (misure reali)") : Ui.s(" (size not set: use MEASURE)", " (scala non impostata: usa MISURA)")))
                .setItems(items, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { save(w); } }).show();
    }

    private void save(final int what) {
        working = true; stage = Ui.s("Saving", "Salvataggio"); frac = 0; detail = ""; refresh();
        final TriMesh src = mesh; final double un = unit;
        new Thread(new Runnable() { public void run() {
            String err = null; final StringBuilder names = new StringBuilder();
            try {
                String stamp = Store.stamp("UZ3D"); File dir = new File(getCacheDir(), "scan3d_out"); dir.mkdirs();
                String[] ext = {"glb", "ply", "obj", "stl"}; String[] mime = {"model/gltf-binary", "application/octet-stream", "application/octet-stream", "application/octet-stream"};
                for (int k = 0; k < 4; k++) {
                    if (what != 4 && what != k) continue;
                    // real size: metres (millimetres for STL, as 3D printing programs expect); without a scale the model units are kept
                    TriMesh m = new TriMesh(src.v.clone(), src.col, src.tri); if (un > 0) m.scale((float) (k == 3 ? un * 1000 : un)); m.normals();
                    File f = new File(dir, stamp + "." + ext[k]);
                    if (k == 0) MeshIO.glb(m, f); else if (k == 1) MeshIO.ply(m, f); else if (k == 2) MeshIO.obj(m, f); else MeshIO.stl(m, f);
                    Store.saveFile(Scan3DActivity.this, f, f.getName(), mime[k], MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/UltraZoom"); f.delete();
                    if (names.length() > 0) names.append(", "); names.append(f.getName());
                }
            } catch (Throwable t) { err = String.valueOf(t.getMessage() == null ? t : t.getMessage()); }
            final String e = err;
            ui.post(new Runnable() { public void run() { working = false; stage = ""; say(e != null ? Ui.s("Not saved: ", "Non salvato: ") + e : Ui.s("Saved in Download/UltraZoom: ", "Salvato in Download/UltraZoom: ") + names); } });
        } }).start();
    }

    // ------------------------------------------------------------------ help
    private void guide() {
        text(Ui.s("3D scan", "Scansione 3D"), Ui.s(
                "WHAT IT DOES\nPictures taken around a subject become a coloured 3D model: objects, statues, people, animals, rooms, buildings.\n\n"
              + "HOW TO SHOOT\n1. Walk around the subject and take 20-60 pictures, one small step at a time (about one picture every 10 degrees). Each picture must show mostly the same things as the previous one.\n"
              + "2. Keep the subject large in the frame and sharp. Use the normal PHOTO mode with the same lens and no zoom changes; lock focus and exposure if you can.\n"
              + "3. Soft, even light. The subject must not move: a person has to stay still, an animal must be asleep or very calm.\n"
              + "4. For the top and the underside, do a second round from higher up.\n"
              + "A VIDEO works too: move slowly around the subject for 20-40 seconds; the sharpest frames are taken automatically. Pictures give a better result than video.\n\n"
              + "WHAT DOES NOT WORK\nGlass, mirrors, shiny metal, water, and plain surfaces without any detail (a white wall): there is nothing to recognise from one picture to the next. Moving things disappear or leave holes.\n\n"
              + "BUTTONS\nOPEN PHOTOS / VIDEO: choose the material (keep a finger on the first picture, then tap the others).\n"
              + "QUALITY: FAST for a first look, NORMAL, HIGH for the final model (slower, more memory).\n"
              + "SUBJECT: OBJECT keeps only what the pictures look at and drops the surroundings; SCENE keeps everything (rooms, facades, landscapes).\n"
              + "START: computes the model. It can take from under a minute to many minutes; the screen stays on.\n"
              + "VIEW: colour, shape only (to judge the geometry), colour without shading.\n"
              + "MEASURE: tap two points on the model. The first time enter their real distance: this sets the scale, then every other measure is real.\n"
              + "EXPORT: GLB, PLY, OBJ, STL in Download/UltraZoom.\n\n"
              + "ACCURACY\nThe shape is computed from the pictures alone; sizes are as good as the one distance you enter. More pictures, sharper pictures and more overlap give a more complete and more exact model.",
                "COSA FA\nLe foto scattate attorno a un soggetto diventano un modello 3D a colori: oggetti, statue, persone, animali, stanze, edifici.\n\n"
              + "COME SCATTARE\n1. Gira attorno al soggetto e scatta 20-60 foto, un piccolo passo alla volta (circa una foto ogni 10 gradi). Ogni foto deve mostrare in gran parte le stesse cose della precedente.\n"
              + "2. Tieni il soggetto grande nell'inquadratura e nitido. Usa il modo FOTO normale, sempre la stessa ottica e senza cambiare zoom; se puoi blocca fuoco ed esposizione.\n"
              + "3. Luce morbida e uniforme. Il soggetto non deve muoversi: una persona deve restare ferma, un animale deve dormire o essere molto tranquillo.\n"
              + "4. Per la parte alta e quella bassa fai un secondo giro da più in alto.\n"
              + "Va bene anche un VIDEO: muoviti lentamente attorno al soggetto per 20-40 secondi; i fotogrammi più nitidi vengono scelti da soli. Le foto danno un risultato migliore del video.\n\n"
              + "COSA NON FUNZIONA\nVetro, specchi, metallo lucido, acqua e superfici uniformi senza dettagli (un muro bianco): non c'è nulla da riconoscere da una foto all'altra. Le cose che si muovono spariscono o lasciano buchi.\n\n"
              + "PULSANTI\nAPRI FOTO / VIDEO: scegli il materiale (tieni premuta la prima foto, poi tocca le altre).\n"
              + "QUALITÀ: RAPIDA per una prima occhiata, NORMALE, ALTA per il modello finale (più lenta, più memoria).\n"
              + "SOGGETTO: OGGETTO tiene solo ciò che le foto inquadrano ed elimina il contorno; SCENA tiene tutto (stanze, facciate, paesaggi).\n"
              + "AVVIA: calcola il modello. Può servire da meno di un minuto a molti minuti; lo schermo resta acceso.\n"
              + "VISTA: colore, sola forma (per giudicare la geometria), colore senza ombre.\n"
              + "MISURA: tocca due punti sul modello. La prima volta inserisci la loro distanza reale: così fissi la scala, poi ogni altra misura è reale.\n"
              + "ESPORTA: GLB, PLY, OBJ, STL in Download/UltraZoom.\n\n"
              + "PRECISIONE\nLa forma è calcolata dalle sole foto; le misure valgono quanto la distanza che inserisci. Più foto, foto più nitide e più sovrapposizione danno un modello più completo e più esatto."));
    }

    private void text(String title, String body) { new AlertDialog.Builder(this).setTitle(title).setMessage(body).setPositiveButton("OK", null).show(); }

    private String stageName(String s) {
        if (s.equals("features")) return Ui.s("1/7 Details in the pictures", "1/7 Dettagli nelle foto");
        if (s.equals("matching")) return Ui.s("2/7 Linking the pictures", "2/7 Collegamento tra le foto");
        if (s.equals("cameras") || s.equals("adjust")) return Ui.s("3/7 Camera positions", "3/7 Posizioni di scatto");
        if (s.equals("depth")) return Ui.s("4/7 Depth maps", "4/7 Mappe di profondità");
        if (s.equals("check")) return Ui.s("5/7 Cross-check", "5/7 Verifica incrociata");
        if (s.equals("fusion")) return Ui.s("6/7 Fusion", "6/7 Fusione");
        if (s.equals("surface") || s.equals("done")) return Ui.s("7/7 Surface", "7/7 Superficie");
        return s;
    }

    private final class SView extends View {
        String msg; boolean down; private boolean multi, moved; private float lx, ly, sx, sy, mx, my;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG); private final RectF dst = new RectF();
        private final ScaleGestureDetector sg;

        SView() {
            super(Scan3DActivity.this);
            sg = new ScaleGestureDetector(Scan3DActivity.this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(ScaleGestureDetector d) { if (mesh == null) return true; zoom = Math.max(0.4f, Math.min(12f, zoom * d.getScaleFactor())); render(true); return true; }
            });
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { render(false); }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight(); c.drawColor(Ui.dark ? 0xFF101010 : 0xFFE8E8E8);
            if (frame != null && mesh != null) { dst.set(0, 0, w, h); c.drawBitmap(frame, null, dst, p); }
            p.setTypeface(Ui.MONO); p.setStyle(Paint.Style.FILL);
            if (mesh != null && measuring) {   // the two measuring points and the line between them
                float[] a = pA == null ? null : MeshRender.project(fine, w, h, yaw, pitch, zoom, panX, panY, pA), b = pB == null ? null : MeshRender.project(fine, w, h, yaw, pitch, zoom, panX, panY, pB);
                p.setColor(Ui.led); p.setStrokeWidth(Ui.dp(2));
                if (a != null && b != null) c.drawLine(a[0], a[1], b[0], b[1], p);
                if (a != null) c.drawCircle(a[0], a[1], Ui.dp(5), p); if (b != null) c.drawCircle(b[0], b[1], Ui.dp(5), p);
            }
            if (working) {
                p.setColor(0xC0000000); c.drawRect(0, h / 2f - Ui.dp(46), w, h / 2f + Ui.dp(46), p);
                p.setColor(0xFFFFFFFF); p.setTextAlign(Paint.Align.CENTER); p.setTextSize(Ui.dp(15)); c.drawText(stageName(stage) + (detail.length() > 0 ? "  " + detail : ""), w / 2f, h / 2f - Ui.dp(14), p);
                float bw = w * 0.7f, x0 = (w - bw) / 2; p.setColor(0xFF404040); c.drawRect(x0, h / 2f + Ui.dp(4), x0 + bw, h / 2f + Ui.dp(12), p); p.setColor(Ui.led); c.drawRect(x0, h / 2f + Ui.dp(4), x0 + bw * Math.max(0, Math.min(1, frac)), h / 2f + Ui.dp(12), p);
                p.setColor(0xFFB0B0B0); p.setTextSize(Ui.dp(11)); c.drawText(Ui.s("STOP to cancel", "STOP per annullare"), w / 2f, h / 2f + Ui.dp(34), p);
            } else if (mesh == null) {
                p.setColor(Ui.textDim); p.setTextAlign(Paint.Align.CENTER); p.setTextSize(Ui.dp(13));
                String[] lines = (nativeOk ? Ui.s("3D SCAN\n\nOPEN PHOTOS: 20-60 pictures taken\nwalking around the subject\n\nor OPEN VIDEO: a slow turn around it\n\nthen START        ? for the guide", "SCANSIONE 3D\n\nAPRI FOTO: 20-60 foto scattate\ngirando attorno al soggetto\n\noppure APRI VIDEO: un giro lento attorno\n\npoi AVVIA        ? per la guida")
                        : Ui.s("3D SCAN\n\nnot available on this phone\n(a 64-bit ARM processor is needed)", "SCANSIONE 3D\n\nnon disponibile su questo telefono\n(serve un processore ARM a 64 bit)")).split("\n");
                for (int i = 0; i < lines.length; i++) c.drawText(lines[i], w / 2f, h / 2f + (i - lines.length / 2f) * Ui.dp(19), p);
            }
            if (msg != null && !working) {   // message line at the bottom, wrapped
                p.setTextSize(Ui.dp(12)); p.setTextAlign(Paint.Align.CENTER); ArrayList<String> ls = new ArrayList<String>(); StringBuilder cur = new StringBuilder();
                for (String word : msg.split(" ")) { if (cur.length() > 0 && p.measureText(cur + " " + word) > w - Ui.dp(20)) { ls.add(cur.toString()); cur.setLength(0); } if (cur.length() > 0) cur.append(' '); cur.append(word); }
                if (cur.length() > 0) ls.add(cur.toString());
                float lh = Ui.dp(16), y0 = h - Ui.dp(8) - lh * ls.size(); p.setColor(0xB0000000); c.drawRect(0, y0 - Ui.dp(4), w, h, p); p.setColor(0xFFFFFFFF);
                for (int i = 0; i < ls.size(); i++) c.drawText(ls.get(i), w / 2f, y0 + lh * (i + 0.8f), p);
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (mesh == null || working) return true;
            sg.onTouchEvent(e);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: lx = sx = e.getX(); ly = sy = e.getY(); multi = false; moved = false; down = true; break;
                case MotionEvent.ACTION_POINTER_DOWN: multi = true; mx = (e.getX(0) + e.getX(1)) / 2; my = (e.getY(0) + e.getY(1)) / 2; break;
                case MotionEvent.ACTION_MOVE:
                    if (e.getPointerCount() > 1) { float cx = (e.getX(0) + e.getX(1)) / 2, cy = (e.getY(0) + e.getY(1)) / 2; panX += cx - mx; panY += cy - my; mx = cx; my = cy; render(true); break; }
                    if (multi) break;
                    if (!moved && Math.hypot(e.getX() - sx, e.getY() - sy) < Ui.dp(8)) break; moved = true;
                    yaw += (e.getX() - lx) * 0.008f; pitch = Math.max(-1.55f, Math.min(1.55f, pitch + (e.getY() - ly) * 0.008f)); lx = e.getX(); ly = e.getY(); render(true); break;
                case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL:
                    down = false; if (!moved && !multi && e.getActionMasked() == MotionEvent.ACTION_UP) tap(e.getX(), e.getY()); else render(false); break;
            }
            return true;
        }
    }
}
