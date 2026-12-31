package app.ultrazoom.sr.d3;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

/** Mesh files: PLY (binary, vertex colours), OBJ (vertex colours), GLB (glTF 2.0 binary, metres), STL (binary, no colour). */
public final class MeshIO {
    private MeshIO() { }

    public static void ply(TriMesh m, File f) throws IOException {
        OutputStream o = new BufferedOutputStream(new FileOutputStream(f), 1 << 16);
        try {
            o.write(("ply\nformat binary_little_endian 1.0\ncomment UltraZoom SR\nelement vertex " + m.nv() + "\nproperty float x\nproperty float y\nproperty float z\nproperty uchar red\nproperty uchar green\nproperty uchar blue\nelement face " + m.nt() + "\nproperty list uchar int vertex_indices\nend_header\n").getBytes("US-ASCII"));
            ByteBuffer b = ByteBuffer.allocate(15 * 4096).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < m.nv(); i++) { b.putFloat(m.v[i * 3]).putFloat(m.v[i * 3 + 1]).putFloat(m.v[i * 3 + 2]).put((byte) (m.col[i] >> 16)).put((byte) (m.col[i] >> 8)).put((byte) m.col[i]); if (b.remaining() < 15) { o.write(b.array(), 0, b.position()); b.clear(); } }
            o.write(b.array(), 0, b.position()); b = ByteBuffer.allocate(13 * 4096).order(ByteOrder.LITTLE_ENDIAN);
            for (int t = 0; t < m.tri.length; t += 3) { b.put((byte) 3).putInt(m.tri[t]).putInt(m.tri[t + 1]).putInt(m.tri[t + 2]); if (b.remaining() < 13) { o.write(b.array(), 0, b.position()); b.clear(); } }
            o.write(b.array(), 0, b.position());
        } finally { o.close(); }
    }

    /** GLB with a texture picture (JPEG bytes) instead of vertex colours: every triangle has its own three corners. */
    public static void glbTex(TriMesh m, byte[] jpg, File f) throws IOException {
        if (m.nrm == null) m.normals();
        int n = m.tri.length, posLen = n * 12, nrmLen = n * 12, uvLen = n * 8, imgPad = (4 - jpg.length % 4) % 4, binLen = posLen + nrmLen + uvLen + jpg.length + imgPad;
        float[] lo = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE}, hi = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        ByteBuffer bin = ByteBuffer.allocate(binLen).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < n; i++) { int q = m.tri[i]; float x = m.v[q * 3], y = -m.v[q * 3 + 1], z = -m.v[q * 3 + 2]; bin.putFloat(x).putFloat(y).putFloat(z); lo[0] = Math.min(lo[0], x); lo[1] = Math.min(lo[1], y); lo[2] = Math.min(lo[2], z); hi[0] = Math.max(hi[0], x); hi[1] = Math.max(hi[1], y); hi[2] = Math.max(hi[2], z); }
        for (int i = 0; i < n; i++) { int q = m.tri[i]; bin.putFloat(m.nrm[q * 3]).putFloat(-m.nrm[q * 3 + 1]).putFloat(-m.nrm[q * 3 + 2]); }
        for (int i = 0; i < n; i++) bin.putFloat(m.uv[i * 2]).putFloat(m.uv[i * 2 + 1]);
        bin.put(jpg); for (int i = 0; i < imgPad; i++) bin.put((byte) 0);
        String json = String.format(Locale.US, "{\"asset\":{\"version\":\"2.0\",\"generator\":\"UltraZoom SR\"},\"scene\":0,\"scenes\":[{\"nodes\":[0]}],\"nodes\":[{\"mesh\":0}],"
                + "\"images\":[{\"bufferView\":3,\"mimeType\":\"image/jpeg\"}],\"samplers\":[{\"magFilter\":9729,\"minFilter\":9729,\"wrapS\":33071,\"wrapT\":33071}],\"textures\":[{\"sampler\":0,\"source\":0}],"
                + "\"materials\":[{\"pbrMetallicRoughness\":{\"baseColorTexture\":{\"index\":0},\"metallicFactor\":0,\"roughnessFactor\":0.9},\"doubleSided\":true}],"
                + "\"meshes\":[{\"primitives\":[{\"attributes\":{\"POSITION\":0,\"NORMAL\":1,\"TEXCOORD_0\":2},\"material\":0}]}],"
                + "\"buffers\":[{\"byteLength\":%d}],\"bufferViews\":[{\"buffer\":0,\"byteOffset\":0,\"byteLength\":%d,\"target\":34962},{\"buffer\":0,\"byteOffset\":%d,\"byteLength\":%d,\"target\":34962},{\"buffer\":0,\"byteOffset\":%d,\"byteLength\":%d,\"target\":34962},{\"buffer\":0,\"byteOffset\":%d,\"byteLength\":%d}],"
                + "\"accessors\":[{\"bufferView\":0,\"componentType\":5126,\"count\":%d,\"type\":\"VEC3\",\"min\":[%.6g,%.6g,%.6g],\"max\":[%.6g,%.6g,%.6g]},{\"bufferView\":1,\"componentType\":5126,\"count\":%d,\"type\":\"VEC3\"},{\"bufferView\":2,\"componentType\":5126,\"count\":%d,\"type\":\"VEC2\"}]}",
                binLen, posLen, posLen, nrmLen, posLen + nrmLen, uvLen, posLen + nrmLen + uvLen, jpg.length, n, lo[0], lo[1], lo[2], hi[0], hi[1], hi[2], n, n);
        byte[] jb = json.getBytes("UTF-8"); int jpad = (4 - jb.length % 4) % 4, total = 12 + 8 + jb.length + jpad + 8 + binLen;
        OutputStream o = new BufferedOutputStream(new FileOutputStream(f), 1 << 16);
        try {
            ByteBuffer h = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN); h.putInt(0x46546C67).putInt(2).putInt(total).putInt(jb.length + jpad).putInt(0x4E4F534A); o.write(h.array());
            o.write(jb); for (int i = 0; i < jpad; i++) o.write(' ');
            h = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN); h.putInt(binLen).putInt(0x004E4942); o.write(h.array()); o.write(bin.array());
        } finally { o.close(); }
    }

    /** OBJ with texture coordinates; `base` is the common name of the three files (base.obj, base.mtl, base.jpg): this writes the .obj and the .mtl. */
    public static void objTex(TriMesh m, String base, File obj, File mtl) throws IOException {
        OutputStream o = new BufferedOutputStream(new FileOutputStream(mtl), 1 << 12);
        try { o.write(("newmtl scan\nKa 1 1 1\nKd 1 1 1\nKs 0 0 0\nillum 1\nmap_Kd " + base + ".jpg\n").getBytes("US-ASCII")); } finally { o.close(); }
        o = new BufferedOutputStream(new FileOutputStream(obj), 1 << 16);
        try {
            StringBuilder s = new StringBuilder(); o.write(("# UltraZoom SR\nmtllib " + base + ".mtl\nusemtl scan\n").getBytes("US-ASCII"));
            for (int i = 0; i < m.nv(); i++) { s.setLength(0); s.append(String.format(Locale.US, "v %.6g %.6g %.6g\n", m.v[i * 3], m.v[i * 3 + 1], m.v[i * 3 + 2])); o.write(s.toString().getBytes("US-ASCII")); }
            for (int i = 0; i < m.tri.length; i++) { s.setLength(0); s.append(String.format(Locale.US, "vt %.5f %.5f\n", m.uv[i * 2], 1 - m.uv[i * 2 + 1])); o.write(s.toString().getBytes("US-ASCII")); }
            for (int t = 0; t < m.tri.length; t += 3) { s.setLength(0); s.append("f ").append(m.tri[t] + 1).append('/').append(t + 1).append(' ').append(m.tri[t + 1] + 1).append('/').append(t + 2).append(' ').append(m.tri[t + 2] + 1).append('/').append(t + 3).append('\n'); o.write(s.toString().getBytes("US-ASCII")); }
        } finally { o.close(); }
    }

    public static void obj(TriMesh m, File f) throws IOException {
        OutputStream o = new BufferedOutputStream(new FileOutputStream(f), 1 << 16);
        try {
            o.write("# UltraZoom SR - vertex colours after the coordinates (r g b, 0..1)\n".getBytes("US-ASCII")); StringBuilder s = new StringBuilder();
            for (int i = 0; i < m.nv(); i++) { s.setLength(0); s.append(String.format(Locale.US, "v %.6g %.6g %.6g %.3f %.3f %.3f\n", m.v[i * 3], m.v[i * 3 + 1], m.v[i * 3 + 2], ((m.col[i] >> 16) & 255) / 255f, ((m.col[i] >> 8) & 255) / 255f, (m.col[i] & 255) / 255f)); o.write(s.toString().getBytes("US-ASCII")); }
            for (int t = 0; t < m.tri.length; t += 3) { s.setLength(0); s.append("f ").append(m.tri[t] + 1).append(' ').append(m.tri[t + 1] + 1).append(' ').append(m.tri[t + 2] + 1).append('\n'); o.write(s.toString().getBytes("US-ASCII")); }
        } finally { o.close(); }
    }

    public static void stl(TriMesh m, File f) throws IOException {
        OutputStream o = new BufferedOutputStream(new FileOutputStream(f), 1 << 16);
        try {
            byte[] head = new byte[80]; byte[] t = "UltraZoom SR".getBytes("US-ASCII"); System.arraycopy(t, 0, head, 0, t.length); o.write(head);
            ByteBuffer b = ByteBuffer.allocate(50 * 2048).order(ByteOrder.LITTLE_ENDIAN); b.putInt(m.nt()); o.write(b.array(), 0, 4); b.clear();
            for (int i = 0; i < m.tri.length; i += 3) {
                int a = m.tri[i] * 3, c = m.tri[i + 1] * 3, d = m.tri[i + 2] * 3; float[] v = m.v;
                float ux = v[c] - v[a], uy = v[c + 1] - v[a + 1], uz = v[c + 2] - v[a + 2], wx = v[d] - v[a], wy = v[d + 1] - v[a + 1], wz = v[d + 2] - v[a + 2], nx = uy * wz - uz * wy, ny = uz * wx - ux * wz, nz = ux * wy - uy * wx, l = (float) Math.sqrt(nx * nx + ny * ny + nz * nz); if (l < 1e-30f) l = 1;
                b.putFloat(nx / l).putFloat(ny / l).putFloat(nz / l); for (int k = 0; k < 3; k++) b.putFloat(v[a + k]); for (int k = 0; k < 3; k++) b.putFloat(v[c + k]); for (int k = 0; k < 3; k++) b.putFloat(v[d + k]); b.putShort((short) 0);
                if (b.remaining() < 50) { o.write(b.array(), 0, b.position()); b.clear(); }
            }
            o.write(b.array(), 0, b.position());
        } finally { o.close(); }
    }

    /** glTF binary: positions (float), normals (float), colours (unsigned byte, normalised), 32-bit indices. Y is flipped to glTF's Y-up from the camera's Y-down. */
    public static void glb(TriMesh m, File f) throws IOException {
        if (m.nrm == null) m.normals();
        int nv = m.nv(), ni = m.tri.length, posLen = nv * 12, nrmLen = nv * 12, colLen = nv * 4, idxLen = ni * 4, binLen = posLen + nrmLen + colLen + idxLen;
        float[] lo = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE}, hi = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        ByteBuffer bin = ByteBuffer.allocate(binLen).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < nv; i++) { float x = m.v[i * 3], y = -m.v[i * 3 + 1], z = -m.v[i * 3 + 2]; bin.putFloat(x).putFloat(y).putFloat(z); lo[0] = Math.min(lo[0], x); lo[1] = Math.min(lo[1], y); lo[2] = Math.min(lo[2], z); hi[0] = Math.max(hi[0], x); hi[1] = Math.max(hi[1], y); hi[2] = Math.max(hi[2], z); }
        for (int i = 0; i < nv; i++) bin.putFloat(m.nrm[i * 3]).putFloat(-m.nrm[i * 3 + 1]).putFloat(-m.nrm[i * 3 + 2]);
        for (int i = 0; i < nv; i++) bin.put((byte) (m.col[i] >> 16)).put((byte) (m.col[i] >> 8)).put((byte) m.col[i]).put((byte) 255);
        for (int i = 0; i < ni; i++) bin.putInt(m.tri[i]);
        String json = String.format(Locale.US, "{\"asset\":{\"version\":\"2.0\",\"generator\":\"UltraZoom SR\"},\"scene\":0,\"scenes\":[{\"nodes\":[0]}],\"nodes\":[{\"mesh\":0}],"
                + "\"materials\":[{\"pbrMetallicRoughness\":{\"metallicFactor\":0,\"roughnessFactor\":0.9},\"doubleSided\":true}],"
                + "\"meshes\":[{\"primitives\":[{\"attributes\":{\"POSITION\":0,\"NORMAL\":1,\"COLOR_0\":2},\"indices\":3,\"material\":0}]}],"
                + "\"buffers\":[{\"byteLength\":%d}],\"bufferViews\":[{\"buffer\":0,\"byteOffset\":0,\"byteLength\":%d,\"target\":34962},{\"buffer\":0,\"byteOffset\":%d,\"byteLength\":%d,\"target\":34962},{\"buffer\":0,\"byteOffset\":%d,\"byteLength\":%d,\"target\":34962},{\"buffer\":0,\"byteOffset\":%d,\"byteLength\":%d,\"target\":34963}],"
                + "\"accessors\":[{\"bufferView\":0,\"componentType\":5126,\"count\":%d,\"type\":\"VEC3\",\"min\":[%.6g,%.6g,%.6g],\"max\":[%.6g,%.6g,%.6g]},{\"bufferView\":1,\"componentType\":5126,\"count\":%d,\"type\":\"VEC3\"},{\"bufferView\":2,\"componentType\":5121,\"normalized\":true,\"count\":%d,\"type\":\"VEC4\"},{\"bufferView\":3,\"componentType\":5125,\"count\":%d,\"type\":\"SCALAR\"}]}",
                binLen, posLen, posLen, nrmLen, posLen + nrmLen, colLen, posLen + nrmLen + colLen, idxLen, nv, lo[0], lo[1], lo[2], hi[0], hi[1], hi[2], nv, nv, ni);
        byte[] jb = json.getBytes("UTF-8"); int jpad = (4 - jb.length % 4) % 4, bpad = (4 - binLen % 4) % 4, total = 12 + 8 + jb.length + jpad + 8 + binLen + bpad;
        OutputStream o = new BufferedOutputStream(new FileOutputStream(f), 1 << 16);
        try {
            ByteBuffer h = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN); h.putInt(0x46546C67).putInt(2).putInt(total).putInt(jb.length + jpad).putInt(0x4E4F534A); o.write(h.array());
            o.write(jb); for (int i = 0; i < jpad; i++) o.write(' ');
            h = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN); h.putInt(binLen + bpad).putInt(0x004E4942); o.write(h.array()); o.write(bin.array()); for (int i = 0; i < bpad; i++) o.write(0);
        } finally { o.close(); }
    }
}
