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
import app.ultrazoom.sr.d3.Texture;
import app.ultrazoom.sr.d3.TriMesh;

/**
 * 3D scan: pictures (or a video) taken around a subject become a coloured 3D model. Pick the pictures, press START, look at the
 * model, measure on it, export it. Everything is computed on the phone.
 */
public class Scan3DActivity extends Activity {
    private static final int RC_PHOTOS = 1, RC_VIDEO = 2, RC_CAPTURE = 3;
    private static final String[] Q_EN = {"FAST", "NORMAL", "HIGH"}, Q_IT = {"RAPIDA", "NORMALE", "ALTA"};
    /** The last model survives leaving and reopening this screen (same app session). */
    private static TriMesh keepMesh, keepOrig; private static String keepInfo; private static double keepUnit; private static Recon.Result keepRes; private static Recon.Source keepSrc;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SView view; private Ui.LedButton qBtn, kBtn, goBtn, viewBtn, measBtn, refBtn, expBtn, infoBtn;
    private final ArrayList<Uri> photos = new ArrayList<Uri>(); private final ArrayList<File> frames = new ArrayList<File>();
    private int quality = 1, vmode; private boolean object = true, fixedCam, nativeOk, measuring; private volatile boolean working, cancel;
    private double focalHint, unit;   // unit: metres for one model unit (0 = not calibrated yet)
    private int turn;                 // quarter turns to bring the model upright (from the orientation of the first picture)
    private TriMesh mesh, fine, coarse, orig; private String info = "";
    private double[][] gyro;          // per picture of a guided session: camera -> world from the rotation sensor (null entries allowed)
    private Recon.Result lastRes; private Recon.Source lastSrc;   // cameras and pictures of the current model, for the texture
    private int polyTarget, smoothN, holeRim;   // refinement applied to the original result (0 = none)
    private String stage = "", detail = ""; private float frac;
    private float yaw, pitch, zoom = 1, panX, panY; private volatile int gen; private Bitmap frame;
    private float[] zbuf; private int zw, zh; private float zyaw, zpitch, zzoom, zpx, zpy;   // z-buffer of the picture on screen, for picking
    private float[] pA, pB;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        getWindow().setStatusBarColor(Ui.bg); getWindow().setNavigationBarColor(Ui.bg);
        quality = Ui.prefs(this).getInt("s3q", 1); object = Ui.prefs(this).getBoolean("s3o", true); fixedCam = Ui.prefs(this).getBoolean("s3f", false);
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(Ui.bg);
        LinearLayout top = new LinearLayout(this);
        top.addView(btn("◄", "CAM", new Runnable() { public void run() { onBackPressed(); } }), lp(0, Ui.dp(40), 1));
        top.addView(btn(Ui.s("NEW", "NUOVA"), Ui.s("CAPTURE", "RIPRESA"), new Runnable() { public void run() { capture(); } }), lp(0, Ui.dp(40), 1.5f));
        top.addView(btn(Ui.s("OPEN", "APRI"), "…", new Runnable() { public void run() { openDialog(); } }), lp(0, Ui.dp(40), 1.1f));
        top.addView(btn("", "?", new Runnable() { public void run() { guide(); } }), lp(0, Ui.dp(40), 0.7f));
        root.addView(top, lp(-1, -2, 0));
        view = new SView(); root.addView(view, lp(-1, 0, 1));
        LinearLayout r1 = new LinearLayout(this);
        qBtn = btn(Ui.s("QUALITY", "QUALITÀ"), "", new Runnable() { public void run() { if (working) return; quality = (quality + 1) % 3; Ui.prefs(Scan3DActivity.this).edit().putInt("s3q", quality).apply(); refresh(); } });
        kBtn = btn(Ui.s("SUBJECT", "SOGGETTO"), "", new Runnable() { public void run() { if (working) return; if (fixedCam) { fixedCam = false; object = true; } else if (object) object = false; else { fixedCam = true; object = true; } Ui.prefs(Scan3DActivity.this).edit().putBoolean("s3o", object).putBoolean("s3f", fixedCam).apply(); refresh(); } });
        goBtn = btn("3D", "", new Runnable() { public void run() { if (working) { cancel = true; detail = Ui.s("stopping…", "arresto…"); view.invalidate(); } else start(); } });
        r1.addView(qBtn, lp(0, Ui.dp(46), 1)); r1.addView(kBtn, lp(0, Ui.dp(46), 1)); r1.addView(goBtn, lp(0, Ui.dp(46), 1.2f));
        root.addView(r1, lp(-1, -2, 0));
        LinearLayout r2 = new LinearLayout(this);
        viewBtn = btn(Ui.s("VIEW", "VISTA"), "", new Runnable() { public void run() { if (mesh == null) return; vmode = (vmode + 1) % 3; refresh(); render(false); } });
        measBtn = btn(Ui.s("MEASURE", "MISURA"), "", new Runnable() { public void run() { if (mesh == null || working) return; measuring = !measuring; pA = pB = null; refresh(); view.invalidate(); } });
        refBtn = btn(Ui.s("REFINE", "RIFINISCI"), "", new Runnable() { public void run() { refineDialog(); } });
        expBtn = btn(Ui.s("EXPORT", "ESPORTA"), "", new Runnable() { public void run() { export(); } });
        infoBtn = btn("INFO", "", new Runnable() { public void run() { if (info.length() > 0) text("INFO", info); } });
        r2.addView(viewBtn, lp(0, Ui.dp(46), 1)); r2.addView(measBtn, lp(0, Ui.dp(46), 1)); r2.addView(refBtn, lp(0, Ui.dp(46), 1.1f)); r2.addView(expBtn, lp(0, Ui.dp(46), 1)); r2.addView(infoBtn, lp(0, Ui.dp(46), 0.6f));
        root.addView(r2, lp(-1, -2, 0));
        setContentView(root);
        try { Recon.loadNative(); nativeOk = true; } catch (Throwable t) { nativeOk = false; }
        if (keepMesh != null) { info = keepInfo == null ? "" : keepInfo; unit = keepUnit; orig = keepOrig; lastRes = keepRes; lastSrc = keepSrc; setMesh(keepMesh); }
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
        kBtn.set(fixedCam ? Ui.s("TURNING", "CHE RUOTA") : object ? Ui.s("OBJECT", "OGGETTO") : Ui.s("SCENE", "SCENA"), fixedCam);
        goBtn.caption = working ? "" : "3D"; goBtn.set(working ? "STOP" : Ui.s("START", "AVVIA"), working || (sourceCount() >= 3 && nativeOk && mesh == null));
        viewBtn.set(mesh == null ? "—" : vmode == 0 ? Ui.s("COLOUR", "COLORE") : vmode == 1 ? Ui.s("SHAPE", "FORMA") : Ui.s("FLAT", "PIATTO"), false);
        measBtn.set(mesh == null ? "—" : measuring ? Ui.s("ON", "ATTIVA") : unit > 0 ? Ui.s("READY", "PRONTA") : Ui.s("SET", "TARARE"), measuring);
        expBtn.set(mesh == null ? "—" : "GLB PLY…", false); refBtn.set(mesh == null ? "—" : mesh.uv != null ? "TEXTURE ✓" : (mesh.nt() >= 10000 ? mesh.nt() / 1000 + "k" : String.valueOf(mesh.nt())) + Ui.s(" tri", " tri"), mesh != null && mesh.uv != null); infoBtn.set(info.length() > 0 ? "≡" : "—", false);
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
        if (rc == RC_CAPTURE) { String d = data.getStringExtra("dir"); if (d == null) return; File sd = new File(d); if (isVideoSession(sd)) { extractSession(sd, data.getBooleanExtra("build", false)); return; } if (loadSession(sd) && data.getBooleanExtra("build", false)) start(); return; }
        if (rc == RC_PHOTOS) {
            gyro = null; photos.clear(); frames.clear(); ClipData cd = data.getClipData();
            if (cd != null) for (int i = 0; i < cd.getItemCount(); i++) { Uri u = cd.getItemAt(i).getUri(); if (u != null) photos.add(u); }
            else if (data.getData() != null) photos.add(data.getData());
            readExif(); dropModel();
            say(photos.size() < 3 ? Ui.s("Pick at least 3 pictures (20-60 work best): keep a finger on the first one, then tap the others", "Scegli almeno 3 foto (meglio 20-60): tieni premuta la prima, poi tocca le altre")
                    : photos.size() + Ui.s(" pictures ready. Press START.", " foto pronte. Premi AVVIA."));
        } else if (rc == RC_VIDEO && data.getData() != null) { gyro = null; photos.clear(); frames.clear(); dropModel(); extract(data.getData()); }
    }

    // ------------------------------------------------------------------ guided capture and stored sessions
    private void capture() {
        if (working) return;
        final String[] items = new String[SCHEMES.length]; for (int i = 0; i < items.length; i++) items[i] = Capture3DActivity.name(SCHEMES[i]) + "\n" + Capture3DActivity.describe(SCHEMES[i]);
        new Ui.Dlg(this).setTitle(Ui.s("What are you scanning?", "Cosa vuoi riprendere?")).setItems(items, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            try { Intent i = new Intent(Scan3DActivity.this, Capture3DActivity.class); i.putExtra("scheme", SCHEMES[w]); startActivityForResult(i, RC_CAPTURE); } catch (Throwable t) { say(String.valueOf(t.getMessage())); }
        } }).show();
    }
    private static final int[] SCHEMES = {Capture3DActivity.MANUAL, Capture3DActivity.ORBIT, Capture3DActivity.SPIRAL, Capture3DActivity.ARC, Capture3DActivity.TURNHAND, Capture3DActivity.TURNTABLE, Capture3DActivity.FACADE, Capture3DActivity.ROOM, Capture3DActivity.FREE};

    private void openDialog() {
        if (working) return;
        new Ui.Dlg(this).setTitle(Ui.s("Open", "Apri")).setItems(new String[]{Ui.s("Sessions shot with the guide (stored in the app)", "Riprese fatte con la guida (conservate nell'app)"), Ui.s("Photos from the gallery", "Foto dalla galleria"), Ui.s("A video from the gallery", "Un video dalla galleria")},
                new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { if (w == 0) sessions(); else pick(w == 1 ? RC_PHOTOS : RC_VIDEO); } }).show();
    }

    private void sessions() {
        File[] ds = Capture3DActivity.sessionsDir(this).listFiles(); final ArrayList<File> list = new ArrayList<File>();
        if (ds != null) { java.util.Arrays.sort(ds); for (int i = ds.length - 1; i >= 0; i--) if (ds[i].isDirectory() && new File(ds[i], "meta.txt").exists()) list.add(ds[i]); }
        if (list.isEmpty()) { say(Ui.s("No stored session yet: use NEW CAPTURE", "Nessuna ripresa conservata: usa NUOVA RIPRESA")); return; }
        String[] names = new String[list.size()];
        for (int i = 0; i < names.length; i++) { String[] fl = list.get(i).list(); int n = 0; if (fl != null) for (String f : fl) if (f.endsWith(".jpg")) n++; names[i] = list.get(i).getName().replace('_', ' ') + "\n" + (n == 0 && isVideoSession(list.get(i)) ? Ui.s("video, frames not taken out yet", "video, fotogrammi non ancora estratti") : n + Ui.s(" pictures", " foto")); }
        new Ui.Dlg(this).setTitle(Ui.s("Stored sessions", "Riprese conservate")).setItems(names, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            final File dir = list.get(w);
            new Ui.Dlg(Scan3DActivity.this).setTitle(dir.getName().replace('_', ' ')).setItems(new String[]{Ui.s("Open", "Apri"), Ui.s("Delete", "Elimina")}, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d2, int k) {
                if (k == 0 && isVideoSession(dir)) extractSession(dir, false); else if (k == 0) { if (loadSession(dir)) say(frames.size() + Ui.s(" pictures ready. Press START.", " foto pronte. Premi AVVIA.")); } else { Store.deleteDir(dir); say(Ui.s("Deleted", "Eliminata")); }
            } }).show();
        } }).show();
    }

    /** A guided session that holds a recorded video whose frames have not been taken out yet. */
    private static boolean isVideoSession(File dir) { if (!new File(dir, "video.mp4").exists()) return false; String[] fl = dir.list(); if (fl != null) for (String f : fl) if (f.startsWith("img_")) return false; return true; }

    /**
     * Take the frames for the scan out of the video of a guided session. With the sensor log recorded with it, the frames are chosen where the view
     * has really changed and the phone was turning slowest, and each gets the phone orientation of its instant; without the log, evenly spaced.
     * The frames are stored in the session as pictures, so this is done once.
     */
    private void extractSession(final File dir, final boolean build) {
        working = true; cancel = false; stage = Ui.s("Reading the video", "Lettura del video"); frac = 0; detail = ""; refresh(); keepOn(true);
        new Thread(new Runnable() { public void run() {
            String err = null; int made = 0; boolean sensor = false; MediaMetadataRetriever mr = new MediaMetadataRetriever();
            try {
                ArrayList<String> head = new ArrayList<String>(); java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(new File(dir, "meta.txt"))); String ln; while ((ln = br.readLine()) != null) if (!ln.startsWith("img_")) head.add(ln); br.close();
                long[] gt = null; float[][] gr = null; File gf = new File(dir, "video.gyro");
                if (gf.exists()) { ArrayList<long[]> ts = new ArrayList<long[]>(); ArrayList<float[]> rs = new ArrayList<float[]>(); br = new java.io.BufferedReader(new java.io.FileReader(gf));
                    while ((ln = br.readLine()) != null) { String[] p = ln.trim().split(" "); if (p.length < 10) continue; float[] r = new float[9]; for (int k = 0; k < 9; k++) r[k] = Float.parseFloat(p[1 + k]); ts.add(new long[]{Long.parseLong(p[0])}); rs.add(r); } br.close();
                    gt = new long[ts.size()]; gr = new float[ts.size()][]; for (int i = 0; i < gt.length; i++) { gt[i] = ts.get(i)[0]; gr[i] = rs.get(i); } }
                mr.setDataSource(new File(dir, "video.mp4").getPath()); long durMs = Long.parseLong(mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
                long[] times = gt == null ? null : app.ultrazoom.sr.d3.Guide.selectFrames(gt, gr, durMs, 60); sensor = times != null;
                if (times == null) { int slots = durMs < 4000 ? 16 : durMs < 10000 ? 28 : 40; times = new long[slots]; for (int k = 0; k < slots; k++) times[k] = durMs * (2 * k + 1) / (2 * slots); }
                ArrayList<String> lines = new ArrayList<String>();
                for (int k = 0; k < times.length && !cancel; k++) {
                    Bitmap best = null; double bs = -1; long bt = times[k];
                    for (int c = 0; c < (sensor ? 1 : 2); c++) { long tt = times[k] + c * 120; Bitmap bm = mr.getScaledFrameAtTime(tt * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, 2000, 2000); if (bm == null) continue; double s = sensor ? 1 : sharp(bm); if (s > bs) { if (best != null) best.recycle(); best = bm; bs = s; bt = tt; } else bm.recycle(); }
                    if (best != null) { String fn = String.format(Locale.US, "img_%03d.jpg", made); FileOutputStream os = new FileOutputStream(new File(dir, fn)); best.compress(Bitmap.CompressFormat.JPEG, 93, os); os.close(); best.recycle(); made++;
                        StringBuilder s = new StringBuilder(fn); if (gt != null && gt.length > 0) { float[] r = gr[app.ultrazoom.sr.d3.Guide.nearest(gt, bt)]; for (int q = 0; q < 9; q++) s.append(' ').append(String.format(Locale.US, "%.6f", r[q])); } lines.add(s.toString()); }
                    final float fr = (k + 1) / (float) times.length; final int n = made; ui.post(new Runnable() { public void run() { frac = fr; detail = n + ""; view.invalidate(); } });
                }
                if (cancel) { String[] fl = dir.list(); if (fl != null) for (String f : fl) if (f.startsWith("img_")) new File(dir, f).delete(); }
                else { java.io.PrintWriter w = new java.io.PrintWriter(new File(dir, "meta.txt"), "UTF-8"); for (String h : head) w.println(h); for (String l : lines) w.println(l); w.close(); }
            } catch (Throwable t) { err = String.valueOf(t.getMessage()); }
            try { mr.release(); } catch (Throwable t) { /* released */ }
            final String e = err; final int n = made; final boolean sens = sensor;
            ui.post(new Runnable() { public void run() {
                working = false; keepOn(false); stage = "";
                if (cancel) { say(Ui.s("Stopped", "Interrotto")); return; }
                if (e != null || n < 3) { say(Ui.s("Video not usable: ", "Video non utilizzabile: ") + (e != null ? e : Ui.s("too short", "troppo corto"))); return; }
                if (!loadSession(dir)) return;
                say(n + Ui.s(" frames chosen", " fotogrammi scelti") + (sens ? Ui.s(" with the rotation sensor", " con il sensore di rotazione") : Ui.s(" at even intervals", " a intervalli regolari")) + (build ? "" : Ui.s(". Press START.", ". Premi AVVIA.")));
                if (build) start();
            } });
        } }).start();
    }

    /** Device axes -> camera axes of the stored picture (x right, y down, z forward), for the usual sensor mountings. */
    private static double[] camToDevice(int sensorOri) {
        switch (((sensorOri % 360) + 360) % 360) { case 270: return new double[]{0, 1, 0, 1, 0, 0, 0, 0, -1}; case 0: return new double[]{1, 0, 0, 0, -1, 0, 0, 0, -1}; case 180: return new double[]{-1, 0, 0, 0, 1, 0, 0, 0, -1}; default: return new double[]{0, -1, 0, -1, 0, 0, 0, 0, -1}; }
    }

    /** Use the pictures of a guided session as the source: files, focal length and the phone orientation of every picture. */
    private boolean loadSession(File dir) {
        try {
            java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(new File(dir, "meta.txt"))); String ln; double focal = 0; int ori = 90; ArrayList<File> fs = new ArrayList<File>(); ArrayList<double[]> gs = new ArrayList<double[]>();
            while ((ln = br.readLine()) != null) {
                if (ln.startsWith("focal=")) focal = Double.parseDouble(ln.substring(6).trim()); else if (ln.startsWith("sensor=")) ori = Integer.parseInt(ln.substring(7).trim());
                else if (ln.startsWith("img_")) { String[] p = ln.trim().split(" "); File f = new File(dir, p[0]); if (!f.exists()) continue; fs.add(f); double[] g = null; if (p.length >= 10) { g = new double[9]; for (int k = 0; k < 9; k++) g[k] = Double.parseDouble(p[1 + k]); } gs.add(g); }
            }
            br.close(); if (fs.size() < 3) { say(Ui.s("This session has fewer than 3 pictures", "Questa ripresa ha meno di 3 foto")); return false; }
            double[] C = camToDevice(ori); double[][] gy = new double[fs.size()][];
            for (int i = 0; i < gy.length; i++) { double[] g = gs.get(i); if (g == null) continue; double[] s = new double[9]; for (int r = 0; r < 3; r++) for (int c = 0; c < 3; c++) s[r * 3 + c] = g[r * 3] * C[c] + g[r * 3 + 1] * C[3 + c] + g[r * 3 + 2] * C[6 + c]; gy[i] = s; }
            photos.clear(); frames.clear(); frames.addAll(fs); gyro = gy; focalHint = focal > 0.3 && focal < 3 ? focal : 0; dropModel(); int o = ((ori % 360) + 360) % 360; turn = o == 90 ? 1 : o == 180 ? 2 : o == 270 ? 3 : 0;   // used only if the rotation sensor cannot stand the model up
            fixedCam = dir.getName().endsWith("TURNHAND") || dir.getName().endsWith("TURNTABLE"); if (fixedCam) { object = true; gyro = null; }
            else if (dir.getName().endsWith("FACADE") || dir.getName().endsWith("ROOM")) object = false; else if (!dir.getName().endsWith("FREE") && !dir.getName().endsWith("MANUAL")) object = true;
            if (dir.getName().endsWith("MANUAL") || dir.getName().endsWith("FREE")) {   // phone never turned between the pictures: it stood still and the object was turned
                double mx = -1; double[] g0 = null; for (double[] g : gy) { if (g == null) continue; if (g0 == null) { g0 = g; mx = 0; continue; } double tr = 0; for (int k = 0; k < 9; k++) tr += g[k] * g0[k]; mx = Math.max(mx, Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, (tr - 1) / 2))))); }
                if (mx >= 0 && mx < 4) { fixedCam = true; object = true; gyro = null; }
            }   // the scheme says what kind of subject it is
            refresh(); return true;
        } catch (Throwable t) { say(Ui.s("Session not readable: ", "Ripresa non leggibile: ") + t.getMessage()); return false; }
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
        final Recon.Source source = new Recon.Source() { public int count() { return n; } public Mat load(int i, int maxSide) { return Scan3DActivity.this.load(map[i], maxSide); } };
        final double[][] gyroSel; if (gyro != null && photos.isEmpty()) { gyroSel = new double[n][]; for (int k = 0; k < n; k++) gyroSel[k] = map[k] < gyro.length ? gyro[map[k]] : null; } else gyroSel = null;
        new Thread(new Runnable() { public void run() {
            Recon.Result r = null; int q = quality;
            for (;;) {
                Recon.Params p = new Recon.Params(); p.quality = q; p.object = object; p.focalRel = focalHint; p.fixedCamera = fixedCam;
                if (gyroSel != null && !fixedCam) p.gyro = gyroSel;
                r = Recon.run(source,
                        p, new Recon.Progress() {
                            long last;
                            public void step(final String st, final float f, final String d) { long now = System.currentTimeMillis(); if (now - last < 120 && f < 1) return; last = now; ui.post(new Runnable() { public void run() { stage = st; frac = f; detail = d; view.invalidate(); } }); }
                            public boolean cancelled() { return cancel; }
                        });
                if ("memory".equals(r.error) && q > 0 && !cancel) { q--; System.gc(); continue; }   // not enough memory: one quality step lower
                break;
            }
            final Recon.Result res = r; final int usedQ = q; final float secs = (System.currentTimeMillis() - t0) / 1000f;
            if (res.mesh != null && turn != 0 && !res.upright) res.rotate(turn == 1 ? new double[]{0, -1, 0, 1, 0, 0, 0, 0, 1} : turn == 2 ? new double[]{-1, 0, 0, 0, -1, 0, 0, 0, 1} : new double[]{0, 1, 0, -1, 0, 0, 0, 0, 1});
            ui.post(new Runnable() { public void run() { lastSrc = res.mesh != null ? source : null; done(res, n, total, usedQ, secs); } });
        } }).start();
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
            if (r.upright) sb.append(Ui.s("Model stood upright with the phone's rotation sensor.\n", "Modello messo in piedi con il sensore di rotazione del telefono.\n"));
            sb.append('\n').append(r.log);
            info = sb.toString(); unit = 0; orig = r.mesh; lastRes = r; polyTarget = 0; smoothN = 0; holeRim = 0; setMesh(r.mesh); keepMesh = r.mesh; keepOrig = orig; keepRes = lastRes; keepSrc = lastSrc; keepInfo = info; keepUnit = 0;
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

    private void dropModel() { orig = null; lastRes = null; lastSrc = null; keepOrig = null; keepRes = null; keepSrc = null; mesh = fine = coarse = null; frame = null; zbuf = null; pA = pB = null; measuring = false; keepMesh = null; gen++; refresh(); }

    private void setMesh(TriMesh m) {
        mesh = m; fine = m.uv != null ? m : m.limit(260000); if (fine.nrm == null) fine.normals(); coarse = m.limit(45000); coarse.normals(); keepMesh = m;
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
        new Ui.Dlg(this).setTitle(Ui.s("Real distance between the two points (cm)", "Distanza reale tra i due punti (cm)"))
                .setMessage(Ui.s("Pictures give the shape but not the size. Enter one distance you know (measured with a ruler): from then on every measure and every exported file is in real units.", "Le foto danno la forma ma non la grandezza. Inserisci una distanza che conosci (misurata col metro): da quel momento ogni misura e ogni file esportato è in unità reali."))
                .setView(e).setNegativeButton(Ui.s("Cancel", "Annulla"), null)
                .setPositiveButton("OK", new DialogInterface.OnClickListener() { public void onClick(DialogInterface di, int w) {
                    double cm; try { cm = Double.parseDouble(e.getText().toString().trim().replace(',', '.')); } catch (Throwable t) { cm = 0; }
                    if (!(cm > 0) || !(modelDist > 0)) { say(Ui.s("Value not valid", "Valore non valido")); return; }
                    unit = cm / 100.0 / modelDist; keepUnit = unit; float[] b = mesh.bounds();
                    say(Ui.s("Scale set. Model size: ", "Scala impostata. Dimensioni del modello: ") + len((b[3] - b[0]) * unit) + " x " + len((b[4] - b[1]) * unit) + " x " + len((b[5] - b[2]) * unit));
                } }).show();
    }

    // ------------------------------------------------------------------ refinement and texture
    private void refineDialog() {
        if (mesh == null || working) return;
        final boolean can = orig != null;
        String[] items = {Ui.s("Polygons: ", "Poligoni: ") + (polyTarget == 0 ? Ui.s("all", "tutti") : String.valueOf(polyTarget)), Ui.s("Smoothing: ", "Lisciatura: ") + new String[]{Ui.s("none", "nessuna"), Ui.s("light", "leggera"), Ui.s("medium", "media"), Ui.s("strong", "forte")}[Math.min(3, smoothN == 0 ? 0 : smoothN <= 2 ? 1 : smoothN <= 5 ? 2 : 3)],
                Ui.s("Close holes: ", "Chiudi buchi: ") + (holeRim == 0 ? Ui.s("no", "no") : holeRim <= 20 ? Ui.s("small", "piccoli") : holeRim <= 60 ? Ui.s("medium", "medi") : Ui.s("large", "grandi")),
                Ui.s("TEXTURE from the pictures (sharp colour; do it last)", "TEXTURE dalle foto (colore nitido; da fare per ultima)"), Ui.s("Back to the original model", "Torna al modello originale")};
        new Ui.Dlg(this).setTitle(Ui.s("Refine the model", "Rifinisci il modello") + "  (" + mesh.nt() + Ui.s(" triangles)", " triangoli)")).setItems(items, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            if (w == 3) { texture(); return; }
            if (!can) { say(Ui.s("Run START again to refine this model", "Rifai AVVIA per rifinire questo modello")); return; }
            if (w == 4) { polyTarget = 0; smoothN = 0; holeRim = 0; rebuild(); return; }
            final int full = orig.nt();
            final String[] opt = w == 0 ? new String[]{Ui.s("All (", "Tutti (") + full + ")", "50 %  (" + full / 2 + ")", "25 %  (" + full / 4 + ")", "10 %  (" + full / 10 + ")", "5 %  (" + full / 20 + ")", Ui.s("A number…", "Un numero…")}
                    : w == 1 ? new String[]{Ui.s("None", "Nessuna"), Ui.s("Light", "Leggera"), Ui.s("Medium", "Media"), Ui.s("Strong", "Forte")} : new String[]{Ui.s("No", "No"), Ui.s("Small", "Piccoli"), Ui.s("Medium", "Medi"), Ui.s("Large", "Grandi")};
            final int what = w;
            new Ui.Dlg(Scan3DActivity.this).setItems(opt, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d2, int k) {
                if (what == 0) { if (k == 5) { askNumber(full); return; } polyTarget = k == 0 ? 0 : k == 1 ? full / 2 : k == 2 ? full / 4 : k == 3 ? full / 10 : full / 20; }
                else if (what == 1) smoothN = new int[]{0, 2, 5, 10}[k]; else holeRim = new int[]{0, 20, 60, 200}[k];
                rebuild();
            } }).show();
        } }).show();
    }

    private void askNumber(final int full) {
        final EditText e = new EditText(this); e.setInputType(InputType.TYPE_CLASS_NUMBER); e.setHint("1000 - " + full);
        new Ui.Dlg(this).setTitle(Ui.s("Number of triangles", "Numero di triangoli")).setView(e).setNegativeButton(Ui.s("Cancel", "Annulla"), null).setPositiveButton("OK", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            int n; try { n = Integer.parseInt(e.getText().toString().trim()); } catch (Throwable t) { n = 0; } if (n < 500) { say(Ui.s("Value not valid", "Valore non valido")); return; } polyTarget = n >= full ? 0 : n; rebuild();
        } }).show();
    }

    /** Apply the chosen refinement to the original result: holes, smoothing, number of polygons (in this order). The texture, if any, must be made again. */
    private void rebuild() {
        if (orig == null || working) return; working = true; stage = Ui.s("Refining", "Rifinitura"); frac = 0.5f; detail = ""; refresh();
        final TriMesh src = orig; final int pt = polyTarget, sn = smoothN, hr = holeRim; final double un = unit;
        new Thread(new Runnable() { public void run() {
            TriMesh m = null; int closed = 0; String err = null;
            try { m = src.copy(); m.uv = null; m.tex = null; if (hr > 0) closed = m.fillHoles(hr); if (sn > 0) m.smooth(sn); if (pt > 0) m = m.limit(pt); m.normals(); } catch (Throwable t) { err = String.valueOf(t); m = null; }
            final TriMesh fm = m; final int fc = closed; final String fe = err;
            ui.post(new Runnable() { public void run() { working = false; stage = ""; if (fm == null) { say(Ui.s("Not done: ", "Non riuscito: ") + fe); return; } setMesh(fm); unit = un; say(fm.nt() + Ui.s(" triangles", " triangoli") + (hr > 0 ? ", " + fc + Ui.s(" holes closed", " buchi chiusi") : "")); } });
        } }).start();
    }

    /** Paint the model with the pictures themselves (a texture image) instead of one colour per vertex. */
    private void texture() {
        if (mesh == null || working) return;
        if (lastRes == null || lastSrc == null || lastRes.camR == null) { say(Ui.s("The pictures of this model are no longer open: run START again, then TEXTURE", "Le foto di questo modello non sono più aperte: rifai AVVIA, poi TEXTURE")); return; }
        working = true; cancel = false; stage = "texture"; frac = 0; detail = ""; refresh(); keepOn(true);
        final TriMesh base = mesh; final Recon.Result res = lastRes; final Recon.Source so = lastSrc; final double un = unit;
        new Thread(new Runnable() { public void run() {
            TriMesh m = null; int used = 0; String err = null; int side = Runtime.getRuntime().maxMemory() >= 380L * 1024 * 1024 ? 4096 : 2048;
            Recon.Progress pg = new Recon.Progress() { long last; public void step(final String st, final float f, final String d) { long now = System.currentTimeMillis(); if (now - last < 150) return; last = now; ui.post(new Runnable() { public void run() { stage = st; frac = f; view.invalidate(); } }); } public boolean cancelled() { return cancel; } };
            for (int attempt = 0; attempt < 2; attempt++) {
                try { int cap = Math.min(150000, Texture.maxTriangles(side) / 4); m = base.copy(); m.uv = null; m.tex = null; if (m.nt() > cap) m = m.limit(cap); m.normals(); used = Texture.apply(m, res, so, 2000, side, pg); err = null; break; }
                catch (OutOfMemoryError e) { m = null; err = "memory"; System.gc(); side = 2048; } catch (Throwable t) { m = null; err = String.valueOf(t); break; }
            }
            final TriMesh fm = m; final int fu = used; final String fe = err; final int fs = side;
            ui.post(new Runnable() { public void run() {
                working = false; keepOn(false); stage = "";
                if (cancel) { say(Ui.s("Stopped", "Interrotto")); return; }
                if (fm == null || fu <= 0 || fm.uv == null) { say(Ui.s("Texture not made: ", "Texture non riuscita: ") + (fe == null ? Ui.s("no picture sees the model", "nessuna foto vede il modello") : fe)); return; }
                setMesh(fm); unit = un; vmode = 2; refresh(); render(false); say(Ui.s("Texture ", "Texture ") + fs + "x" + fs + Ui.s(" from ", " da ") + fu + Ui.s(" pictures on ", " foto su ") + fm.nt() + Ui.s(" triangles. GLB and OBJ export it.", " triangoli. GLB e OBJ la esportano."));
            } });
        } }).start();
    }

    // ------------------------------------------------------------------ export
    private void export() {
        if (mesh == null || working) return;
        final String[] items = {(mesh.uv != null ? Ui.s("GLB - with texture, opens everywhere", "GLB - con texture, si apre ovunque") : Ui.s("GLB - colour, opens everywhere (phone viewers, Blender, web)", "GLB - a colori, si apre ovunque (visualizzatori del telefono, Blender, web)")),
                Ui.s("PLY - colour, for MeshLab / CloudCompare / Blender", "PLY - a colori, per MeshLab / CloudCompare / Blender"),
                (mesh.uv != null ? Ui.s("OBJ - with texture (3 files: obj, mtl, jpg)", "OBJ - con texture (3 file: obj, mtl, jpg)") : Ui.s("OBJ - colour per vertex", "OBJ - colore per vertice")),
                Ui.s("STL - shape only, for 3D printing (millimetres)", "STL - solo forma, per stampa 3D (millimetri)"),
                Ui.s("All four", "Tutti e quattro")};
        new Ui.Dlg(this).setTitle(Ui.s("Export the model", "Esporta il modello") + (unit > 0 ? Ui.s(" (real size)", " (misure reali)") : Ui.s(" (size not set: use MEASURE)", " (scala non impostata: usa MISURA)")))
                .setItems(items, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { save(w); } }).show();
    }

    private void save(final int what) {
        working = true; stage = Ui.s("Saving", "Salvataggio"); frac = 0; detail = ""; refresh();
        final TriMesh src = mesh; final double un = unit;
        new Thread(new Runnable() { public void run() {
            String err = null; final StringBuilder names = new StringBuilder(); byte[] jpgTex = null;
            try {
                String stamp = Store.stamp("UZ3D"); File dir = new File(getCacheDir(), "scan3d_out"); dir.mkdirs();
                String[] ext = {"glb", "ply", "obj", "stl"}; String[] mime = {"model/gltf-binary", "application/octet-stream", "application/octet-stream", "application/octet-stream"};
                for (int k = 0; k < 4; k++) {
                    if (what != 4 && what != k) continue;
                    // real size: metres (millimetres for STL, as 3D printing programs expect); without a scale the model units are kept
                    TriMesh m = src.copy(); if (un > 0) m.scale((float) (k == 3 ? un * 1000 : un)); m.normals();
                    File f = new File(dir, stamp + "." + ext[k]);
                    if (m.uv != null && (k == 0 || k == 2)) {
                        if (jpgTex == null) jpgTex = Texture.jpeg(m, 90);
                        if (k == 0) MeshIO.glbTex(m, jpgTex, f);
                        else { File mtl = new File(dir, stamp + ".mtl"), jf = new File(dir, stamp + ".jpg"); MeshIO.objTex(m, stamp, f, mtl); FileOutputStream os = new FileOutputStream(jf); os.write(jpgTex); os.close();
                            Store.saveFile(Scan3DActivity.this, mtl, mtl.getName(), "application/octet-stream", MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/UltraZoom"); mtl.delete();
                            Store.saveFile(Scan3DActivity.this, jf, jf.getName(), "image/jpeg", MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/UltraZoom"); jf.delete(); names.append(stamp).append(".mtl, ").append(stamp).append(".jpg, "); }
                    } else if (k == 0) MeshIO.glb(m, f); else if (k == 1) MeshIO.ply(m, f); else if (k == 2) MeshIO.obj(m, f); else MeshIO.stl(m, f);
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
              + "VIDEO IN THE GUIDED CAPTURE: the VIDEO button records while you move slowly around the subject; the phone's rotation sensor is logged with it. At STOP the frames are chosen by the sensor (where the view has changed, in the calmest instants) and the model is built.\n\nBUTTONS\nNEW CAPTURE: choose the kind of subject (360 turn, 720 spiral, 180 arc for a face, facade, room, free). The pictures are taken by themselves when the view has changed enough and the phone is still; a diagram shows what is covered. DONE builds the model at once. The pictures stay in the app (OPEN > sessions).\nOPEN: stored sessions, or photos / a video from the gallery (keep a finger on the first picture, then tap the others).\nREFINE: number of polygons, smoothing, closing holes, and TEXTURE (colour taken from the pictures at full sharpness; do it last).\n"
              + "QUALITY: FAST for a first look, NORMAL, HIGH for the final model (slower, more memory).\n"
              + "SUBJECT: OBJECT keeps only what the pictures look at and drops the surroundings; SCENE keeps everything (rooms, facades, landscapes); TURNING is for a phone that stood still while the object was turned, by hand or on a turntable (also for photos or a video from the gallery shot that way): whatever does not move between the pictures is treated as background and left out.\n"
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
              + "VIDEO NELLA RIPRESA GUIDATA: il pulsante VIDEO registra mentre ti muovi lentamente attorno al soggetto; insieme viene registrato il sensore di rotazione del telefono. Allo STOP i fotogrammi sono scelti col sensore (dove la vista è cambiata, negli istanti più fermi) e il modello viene creato.\n\nPULSANTI\nNUOVA RIPRESA: scegli il tipo di soggetto (giro 360, spirale 720, arco 180 per un volto, facciata, stanza, libera). Le foto si scattano da sole quando l'inquadratura è cambiata abbastanza e il telefono è fermo; uno schema mostra cosa è già coperto. FINE crea subito il modello. Le foto restano nell'app (APRI > riprese).\nAPRI: riprese conservate, oppure foto / un video dalla galleria (tieni premuta la prima foto, poi tocca le altre).\nRIFINISCI: numero di poligoni, lisciatura, chiusura dei buchi e TEXTURE (colore preso dalle foto a piena nitidezza; da fare per ultima).\n"
              + "QUALITÀ: RAPIDA per una prima occhiata, NORMALE, ALTA per il modello finale (più lenta, più memoria).\n"
              + "SOGGETTO: OGGETTO tiene solo ciò che le foto inquadrano ed elimina il contorno; SCENA tiene tutto (stanze, facciate, paesaggi); CHE RUOTA è per il telefono rimasto fermo mentre l'oggetto veniva ruotato, a mano o su una piattaforma (anche per foto o video dalla galleria fatti così): tutto ciò che non si muove tra una foto e l'altra è considerato sfondo ed escluso.\n"
              + "AVVIA: calcola il modello. Può servire da meno di un minuto a molti minuti; lo schermo resta acceso.\n"
              + "VISTA: colore, sola forma (per giudicare la geometria), colore senza ombre.\n"
              + "MISURA: tocca due punti sul modello. La prima volta inserisci la loro distanza reale: così fissi la scala, poi ogni altra misura è reale.\n"
              + "ESPORTA: GLB, PLY, OBJ, STL in Download/UltraZoom.\n\n"
              + "PRECISIONE\nLa forma è calcolata dalle sole foto; le misure valgono quanto la distanza che inserisci. Più foto, foto più nitide e più sovrapposizione danno un modello più completo e più esatto."));
    }

    private void text(String title, String body) { new Ui.Dlg(this).setTitle(title).setMessage(body).setPositiveButton("OK", null).show(); }

    private String stageName(String s) {
        if (s.equals("features")) return Ui.s("1/7 Details in the pictures", "1/7 Dettagli nelle foto");
        if (s.equals("matching")) return Ui.s("2/7 Linking the pictures", "2/7 Collegamento tra le foto");
        if (s.equals("cameras") || s.equals("adjust")) return Ui.s("3/7 Camera positions", "3/7 Posizioni di scatto");
        if (s.equals("depth")) return Ui.s("4/7 Depth maps", "4/7 Mappe di profondità");
        if (s.equals("check")) return Ui.s("5/7 Cross-check", "5/7 Verifica incrociata");
        if (s.equals("fusion")) return Ui.s("6/7 Fusion", "6/7 Fusione");
        if (s.equals("surface") || s.equals("done")) return Ui.s("7/7 Surface", "7/7 Superficie");
        if (s.equals("texture")) return Ui.s("Texture from the pictures", "Texture dalle foto");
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
                String[] lines = (nativeOk ? Ui.s("3D SCAN\n\nNEW CAPTURE: guided shooting,\nthen the model is built at once\n\nOPEN: stored sessions,\nphotos or a video from the gallery\n\n? for the guide", "SCANSIONE 3D\n\nNUOVA RIPRESA: scatti guidati,\npoi il modello si crea subito\n\nAPRI: riprese conservate,\nfoto o video dalla galleria\n\n? per la guida")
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
