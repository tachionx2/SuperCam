package app.ultrazoom.sr.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal JSON reader / writer (objects = LinkedHashMap, arrays = ArrayList, numbers = Double, strings, Boolean, null). */
public final class Json {
    private final String s; private int p;
    private Json(String s) { this.s = s; }

    public static Object parse(String text) { Json j = new Json(text); j.ws(); Object o = j.val(); j.ws(); if (j.p < j.s.length()) throw j.err("trailing text"); return o; }

    private IllegalArgumentException err(String m) { return new IllegalArgumentException("JSON: " + m + " @" + p); }
    private void ws() { while (p < s.length() && (s.charAt(p) <= ' ' || s.charAt(p) == '\uFEFF')) p++; }

    private Object val() {
        ws(); if (p >= s.length()) throw err("unexpected end");
        char c = s.charAt(p);
        if (c == '{') {
            p++; Map<String, Object> m = new LinkedHashMap<String, Object>(); ws();
            if (p < s.length() && s.charAt(p) == '}') { p++; return m; }
            for (;;) { ws(); if (p >= s.length() || s.charAt(p) != '"') throw err("name expected"); String k = str(); ws(); if (p >= s.length() || s.charAt(p) != ':') throw err(": expected"); p++; m.put(k, val()); ws();
                if (p < s.length() && s.charAt(p) == ',') { p++; continue; } if (p < s.length() && s.charAt(p) == '}') { p++; return m; } throw err(", or } expected"); }
        }
        if (c == '[') {
            p++; List<Object> l = new ArrayList<Object>(); ws();
            if (p < s.length() && s.charAt(p) == ']') { p++; return l; }
            for (;;) { l.add(val()); ws(); if (p < s.length() && s.charAt(p) == ',') { p++; continue; } if (p < s.length() && s.charAt(p) == ']') { p++; return l; } throw err(", or ] expected"); }
        }
        if (c == '"') return str();
        if (s.startsWith("true", p)) { p += 4; return Boolean.TRUE; } if (s.startsWith("false", p)) { p += 5; return Boolean.FALSE; } if (s.startsWith("null", p)) { p += 4; return null; }
        if (s.startsWith("NaN", p)) { p += 3; return Double.NaN; }
        int q = p; while (p < s.length() && "+-0123456789.eE".indexOf(s.charAt(p)) >= 0) p++;
        if (q == p) throw err("unexpected '" + c + "'");
        try { return Double.parseDouble(s.substring(q, p)); } catch (NumberFormatException e) { throw err("bad number"); }
    }

    private String str() {
        StringBuilder b = new StringBuilder(); p++;
        while (p < s.length()) {
            char c = s.charAt(p++);
            if (c == '"') return b.toString();
            if (c == '\\') { if (p >= s.length()) break; char e = s.charAt(p++);
                switch (e) { case 'n': b.append('\n'); break; case 't': b.append('\t'); break; case 'r': b.append('\r'); break; case 'b': b.append('\b'); break; case 'f': b.append('\f'); break;
                    case 'u': if (p + 4 > s.length()) throw err("bad \\u"); b.append((char) Integer.parseInt(s.substring(p, p + 4), 16)); p += 4; break; default: b.append(e); } }
            else b.append(c);
        }
        throw err("unterminated string");
    }

    @SuppressWarnings("unchecked")
    public static void write(Object o, StringBuilder b) {
        if (o == null) b.append("null");
        else if (o instanceof String) { b.append('"'); String t = (String) o; for (int i = 0; i < t.length(); i++) { char c = t.charAt(i); if (c == '"' || c == '\\') b.append('\\').append(c); else if (c == '\n') b.append("\\n"); else if (c < ' ') b.append(String.format("\\u%04x", (int) c)); else b.append(c); } b.append('"'); }
        else if (o instanceof Number) { double d = ((Number) o).doubleValue(); if (Double.isNaN(d) || Double.isInfinite(d)) b.append("null"); else if (d == Math.rint(d) && Math.abs(d) < 1e15) b.append((long) d); else b.append(Double.toString(d)); }
        else if (o instanceof Boolean) b.append(o.toString());
        else if (o instanceof Map) { b.append('{'); boolean f = true; for (Map.Entry<String, Object> e : ((Map<String, Object>) o).entrySet()) { if (!f) b.append(','); f = false; write(e.getKey(), b); b.append(':'); write(e.getValue(), b); } b.append('}'); }
        else if (o instanceof List) { b.append('['); boolean f = true; for (Object e : (List<Object>) o) { if (!f) b.append(','); f = false; write(e, b); } b.append(']'); }
        else if (o instanceof double[]) { b.append('['); double[] a = (double[]) o; for (int i = 0; i < a.length; i++) { if (i > 0) b.append(','); write(a[i], b); } b.append(']'); }
        else write(o.toString(), b);
    }
}
