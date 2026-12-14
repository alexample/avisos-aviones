package es.avisosaviones;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Foto de una aeronave desde la API pública de Planespotters.net.
 * Las fotos son de sus autores: siempre se muestra el nombre del fotógrafo y el enlace a la foto.
 */
final class Fotos {

    static final class Foto {
        final Bitmap imagen;
        final String fotografo, enlace;
        Foto(Bitmap imagen, String fotografo, String enlace) {
            this.imagen = imagen; this.fotografo = fotografo; this.enlace = enlace;
        }
    }

    private static final Foto SIN_FOTO = new Foto(null, "", "");
    private static final String UA = "AvisosAviones/2.16 (Android; https://github.com/alexample/avisos-aviones)";

    /** Últimas 40 consultas (también las que no tenían foto, para no repetirlas). */
    private static final Map<String, Foto> cache = new LinkedHashMap<String, Foto>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Foto> e) { return size() > 40; }
    };

    private Fotos() {}

    /** Foto por código Mode S y, si no hay, por matrícula. null si no hay ninguna. Hace red: no llamar en el hilo principal. */
    static Foto buscar(String hex, String matricula) {
        String clave = (hex == null ? "" : hex.toLowerCase(Locale.ROOT)) + "|" + (matricula == null ? "" : matricula);
        synchronized (cache) {
            if (cache.containsKey(clave)) {
                Foto f = cache.get(clave);
                return f == SIN_FOTO ? null : f;
            }
        }
        Foto f = null;
        try {
            if (hex != null && hex.matches("[0-9a-fA-F]{6}")) {
                f = desde("https://api.planespotters.net/pub/photos/hex/" + hex.toLowerCase(Locale.ROOT));
            }
            if (f == null && matricula != null && !matricula.trim().isEmpty()) {
                f = desde("https://api.planespotters.net/pub/photos/reg/" + URLEncoder.encode(matricula.trim(), "UTF-8"));
            }
        } catch (Exception ignored) {}
        synchronized (cache) { cache.put(clave, f != null ? f : SIN_FOTO); }
        return f;
    }

    private static Foto desde(String url) throws Exception {
        JSONObject json = new JSONObject(leer(url));
        JSONArray fotos = json.optJSONArray("photos");
        if (fotos == null || fotos.length() == 0) return null;
        JSONObject p = fotos.getJSONObject(0);
        JSONObject grande = p.optJSONObject("thumbnail_large");
        if (grande == null) grande = p.optJSONObject("thumbnail");
        if (grande == null) return null;
        Bitmap b = descargarImagen(grande.optString("src"));
        if (b == null) return null;
        return new Foto(b, p.optString("photographer", "").trim(), p.optString("link", ""));
    }

    private static String leer(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(5_000);
        c.setReadTimeout(6_000);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept", "application/json");
        if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"))) {
            String l;
            while ((l = r.readLine()) != null) sb.append(l);
        }
        return sb.toString();
    }

    private static Bitmap descargarImagen(String url) {
        if (url == null || url.isEmpty()) return null;
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(5_000);
            c.setReadTimeout(8_000);
            c.setRequestProperty("User-Agent", UA);
            if (c.getResponseCode() != 200) return null;
            try (InputStream in = c.getInputStream()) {
                return BitmapFactory.decodeStream(in);
            }
        } catch (Exception e) {
            return null;
        }
    }
}
