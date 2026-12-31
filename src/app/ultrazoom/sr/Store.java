package app.ultrazoom.sr;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.net.Uri;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import app.ultrazoom.sr.core.Tiff;

/** Saving results to the shared media store and small bitmap helpers. */
final class Store {
    static String stamp(String prefix) { return prefix + "_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()); }

    /** Convert the 16-bit working TIFF to an upright JPEG in Pictures/UltraZoom. */
    static Uri saveJpeg(Context c, File tif, String name, int quality) throws IOException {
        Bitmap bm = tiffBitmap(tif, true);
        try { return saveBitmap(c, bm, name, quality); } finally { bm.recycle(); }
    }

    /** Un-rotated JPEG file of the result (texture for the 3D export). */
    static void jpegFile(File tif, File out, int quality) throws IOException {
        Bitmap bm = tiffBitmap(tif, false);
        java.io.FileOutputStream os = new java.io.FileOutputStream(out);
        try { bm.compress(Bitmap.CompressFormat.JPEG, quality, os); } finally { os.close(); bm.recycle(); }
    }

    /** Copy any file to the shared storage (collection + relative path). */
    static Uri saveFile(Context c, File src, String displayName, String mime, Uri collection, String relPath) throws IOException {
        ContentResolver cr = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName); v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, relPath); v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri u = cr.insert(collection, v);
        if (u == null) throw new IOException("MediaStore insert failed");
        OutputStream os = cr.openOutputStream(u); InputStream is = new FileInputStream(src);
        try { byte[] b = new byte[1 << 16]; int n; while ((n = is.read(b)) > 0) os.write(b, 0, n); } finally { os.close(); is.close(); }
        v.clear(); v.put(MediaStore.MediaColumns.IS_PENDING, 0); cr.update(u, v, null, null);
        return u;
    }

    static Bitmap tiffBitmap(File tif, boolean upright) throws IOException {
        Tiff t = Tiff.open(tif);
        Bitmap bm = null;
        try {
            int rot = upright ? Tiff.rotFor(t.orientation) : 0, W = t.w, H = t.h;
            boolean swap = rot == 90 || rot == 270;
            bm = Bitmap.createBitmap(swap ? H : W, swap ? W : H, Bitmap.Config.ARGB_8888);
            int B = 64; short[] px = new short[B * W * 3]; int[] strip = new int[B * W];
            for (int y0 = 0; y0 < H; y0 += B) {
                int n = Math.min(B, H - y0);
                t.readRows(y0, n, px);
                for (int r = 0; r < n; r++) for (int x = 0; x < W; x++) {
                    int q = (r * W + x) * 3;
                    int v = 0xFF000000 | ((px[q] & 0xFFFF) >>> 8) << 16 | ((px[q + 1] & 0xFFFF) >>> 8) << 8 | ((px[q + 2] & 0xFFFF) >>> 8);
                    if (rot == 90) strip[x * n + (n - 1 - r)] = v;
                    else if (rot == 180) strip[(n - 1 - r) * W + (W - 1 - x)] = v;
                    else if (rot == 270) strip[(W - 1 - x) * n + r] = v;
                    else strip[r * W + x] = v;
                }
                if (rot == 90) bm.setPixels(strip, 0, n, H - y0 - n, 0, n, W);
                else if (rot == 180) bm.setPixels(strip, 0, W, 0, H - y0 - n, W, n);
                else if (rot == 270) bm.setPixels(strip, 0, n, y0, 0, n, W);
                else bm.setPixels(strip, 0, W, 0, y0, W, n);
            }
            Bitmap r = bm; bm = null;
            return r;
        } finally { t.close(); if (bm != null) bm.recycle(); }
    }

    /** JPEG with GPano XMP metadata so that gallery apps recognise the equirectangular image as a 360 photo. */
    static Uri savePhotosphere(Context c, Bitmap bm, String name, int quality) throws IOException {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(1 << 20);
        bm.compress(Bitmap.CompressFormat.JPEG, quality, bo);
        byte[] j = bo.toByteArray(); int w = bm.getWidth(), h = bm.getHeight();
        String x = "http://ns.adobe.com/xap/1.0/\0<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\"><rdf:Description rdf:about=\"\" xmlns:GPano=\"http://ns.google.com/photos/1.0/panorama/\""
                + " GPano:ProjectionType=\"equirectangular\" GPano:UsePanoramaViewer=\"True\" GPano:FullPanoWidthPixels=\"" + w + "\" GPano:FullPanoHeightPixels=\"" + h + "\" GPano:CroppedAreaImageWidthPixels=\"" + w
                + "\" GPano:CroppedAreaImageHeightPixels=\"" + h + "\" GPano:CroppedAreaLeftPixels=\"0\" GPano:CroppedAreaTopPixels=\"0\"/></rdf:RDF></x:xmpmeta>";
        byte[] xb = x.getBytes("UTF-8"); int len = xb.length + 2;
        ContentResolver cr = c.getContentResolver(); ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name + ".jpg"); v.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/UltraZoom"); v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri u = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        if (u == null) throw new IOException("MediaStore insert failed");
        OutputStream os = cr.openOutputStream(u);
        try { os.write(j, 0, 2); os.write(0xFF); os.write(0xE1); os.write(len >> 8); os.write(len & 255); os.write(xb); os.write(j, 2, j.length - 2); } finally { os.close(); }
        v.clear(); v.put(MediaStore.MediaColumns.IS_PENDING, 0); cr.update(u, v, null, null);
        return u;
    }

    static Uri saveBitmap(Context c, Bitmap bm, String name, int quality) throws IOException {
        ContentResolver cr = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name + ".jpg"); v.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
        v.put(MediaStore.MediaColumns.WIDTH, bm.getWidth()); v.put(MediaStore.MediaColumns.HEIGHT, bm.getHeight());
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/UltraZoom"); v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri u = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        if (u == null) throw new IOException("MediaStore insert failed");
        OutputStream os = cr.openOutputStream(u);
        try { bm.compress(Bitmap.CompressFormat.JPEG, quality, os); } finally { os.close(); }
        v.clear(); v.put(MediaStore.MediaColumns.IS_PENDING, 0); cr.update(u, v, null, null);
        return u;
    }

    /** Copy the 16-bit TIFF to Download/UltraZoom. */
    static void saveTiff(Context c, File tif, String name) throws IOException {
        ContentResolver cr = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name + ".tif"); v.put(MediaStore.MediaColumns.MIME_TYPE, "image/tiff");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/UltraZoom"); v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri u = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (u == null) throw new IOException("MediaStore insert failed");
        OutputStream os = cr.openOutputStream(u); InputStream is = new FileInputStream(tif);
        try { byte[] b = new byte[1 << 16]; int n; while ((n = is.read(b)) > 0) os.write(b, 0, n); } finally { os.close(); is.close(); }
        v.clear(); v.put(MediaStore.MediaColumns.IS_PENDING, 0); cr.update(u, v, null, null);
    }

    static Bitmap toBitmap(float[][] rgb, int w, int h) {
        int[] px = new int[w * h];
        for (int i = 0; i < w * h; i++) {
            int r = (int) (rgb[0][i] * 255f + 0.5f), g = (int) (rgb[1][i] * 255f + 0.5f), b = (int) (rgb[2][i] * 255f + 0.5f);
            px[i] = 0xFF000000 | (r < 0 ? 0 : r > 255 ? 255 : r) << 16 | (g < 0 ? 0 : g > 255 ? 255 : g) << 8 | (b < 0 ? 0 : b > 255 ? 255 : b);
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
    }

    static Bitmap rotate(Bitmap b, int rot) {
        if (rot == 0) return b;
        Matrix m = new Matrix(); m.postRotate(rot);
        Bitmap o = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        if (o != b) b.recycle();
        return o;
    }

    static Bitmap thumb(File tif, int maxSide) {
        try {
            Tiff t = Tiff.open(tif);
            try {
                int step = Math.max(1, Math.max(t.w, t.h) / maxSide);
                float[][] rgb = t.read(0, 0, t.w, t.h, step);
                int w = (t.w + step - 1) / step, h = (t.h + step - 1) / step;
                return rotate(toBitmap(rgb, w, h), Tiff.rotFor(t.orientation));
            } finally { t.close(); }
        } catch (Throwable e) { return null; }
    }

    static void deleteDir(File d) {
        if (d == null) return;
        File[] fs = d.listFiles();
        if (fs != null) for (File f : fs) { if (f.isDirectory()) deleteDir(f); else f.delete(); }
        d.delete();
    }
}
