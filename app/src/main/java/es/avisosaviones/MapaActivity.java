package es.avisosaviones;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Mapa en directo: tu posición, los círculos de tus alertas y las aeronaves de alrededor,
 * con su rumbo y hacia dónde irán en los próximos 2 minutos. Solo consulta mientras está abierto.
 */
public class MapaActivity extends Activity {

    private static final long CADA_MS = 10_000L;
    private static final String[] BASES = {"https://api.adsb.lol/v2/", "https://opendata.adsb.fi/api/v2/",
            "https://api.airplanes.live/v2/"};

    private WebView web;
    private HandlerThread hilo;
    private Handler fondo;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private LocationManager lm;
    private volatile Location yo;
    private volatile boolean listo = false, visible = false;
    private int base = 0;
    private final Map<String, Long> pausa = new HashMap<>();
    private final Map<String, JSONObject> ultimos = new java.util.concurrent.ConcurrentHashMap<>(); // hex → aparato

    private int dp(float v) { return Ui.dp(this, v); }

    private final LocationListener oyente = new LocationListener() {
        @Override public void onLocationChanged(Location l) {
            yo = l;
            if (listo) ui.post(() -> js("posicion(" + l.getLatitude() + "," + l.getLongitude() + "," + Math.max(10, l.getAccuracy()) + ")"));
        }
        @Override public void onStatusChanged(String p, int s, Bundle b) {}
        @Override public void onProviderEnabled(String p) {}
        @Override public void onProviderDisabled(String p) {}
    };

    private final Runnable vuelta = new Runnable() {
        @Override public void run() {
            if (!visible) return;
            try { refrescar(); } catch (Exception e) { Depuracion.log(MapaActivity.this, "mapa", "error " + e); }
            fondo.postDelayed(this, CADA_MS);
        }
    };

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(Ui.AZUL_OSCURO);

        LinearLayout raiz = new LinearLayout(this);
        raiz.setOrientation(LinearLayout.VERTICAL);
        LinearLayout barra = new LinearLayout(this);
        barra.setGravity(Gravity.CENTER_VERTICAL);
        barra.setBackgroundColor(Ui.AZUL_OSCURO);
        barra.setPadding(dp(8), dp(12), dp(8), dp(12));
        TextView atras = Ui.texto(this, "←", 24, Color.WHITE, true);
        atras.setPadding(dp(12), 0, dp(12), 0);
        atras.setOnClickListener(v -> finish());
        barra.addView(atras);
        barra.addView(Ui.texto(this, "🗺️ Mapa en directo", 20, Color.WHITE, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView centrar = Ui.texto(this, "◎", 24, Color.WHITE, false);
        centrar.setPadding(dp(12), 0, dp(12), 0);
        centrar.setOnClickListener(v -> js("centrar()"));
        barra.addView(centrar);
        raiz.addView(barra);

        web = new WebView(this);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setUserAgentString(ws.getUserAgentString() + " AvisosAviones/2.19");
        web.addJavascriptInterface(new Puente(), "App");
        raiz.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(raiz);
        Ui.ajustarABordes(raiz, barra);

        hilo = new HandlerThread("mapa");
        hilo.start();
        fondo = new Handler(hilo.getLooper());
        lm = getSystemService(LocationManager.class);
        web.loadUrl("file:///android_asset/mapa.html");
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        empezarUbicacion();
        if (listo) { fondo.removeCallbacks(vuelta); fondo.post(vuelta); }
    }

    @Override
    protected void onPause() {
        super.onPause();
        visible = false;
        fondo.removeCallbacks(vuelta);
        try { lm.removeUpdates(oyente); } catch (Exception ignored) {}
    }

    @Override
    protected void onDestroy() {
        hilo.quitSafely();
        web.destroy();
        super.onDestroy();
    }

    private void js(String codigo) {
        if (web != null) web.evaluateJavascript(codigo, null);
    }

    private void empezarUbicacion() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return;
        try {
            for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                if (!lm.isProviderEnabled(p)) continue;
                Location u = lm.getLastKnownLocation(p);
                if (u != null && (yo == null || u.getTime() > yo.getTime())) yo = u;
                lm.requestLocationUpdates(p, 5000L, 10f, oyente, Looper.getMainLooper());
            }
        } catch (SecurityException ignored) {}
    }

    /** Lo que llama la página. */
    private final class Puente {
        @JavascriptInterface public void listo() {
            listo = true;
            ui.post(() -> {
                enviarPosicionYZonas();
                fondo.removeCallbacks(vuelta);
                fondo.post(vuelta);
            });
        }

        @JavascriptInterface public void abrir(String hex) {
            JSONObject a = ultimos.get(hex);
            if (a == null) return;
            String reg = a.optString("r", "").trim(), cs = a.optString("flight", "").trim();
            String url = !reg.isEmpty() ? "https://www.flightradar24.com/data/aircraft/" + reg.toLowerCase(Locale.ROOT)
                    : String.format(Locale.US, "https://www.flightradar24.com/%.4f,%.4f/13", a.optDouble("lat"), a.optDouble("lon"));
            ui.post(() -> startActivity(AbrirFr24Activity.intentPara(MapaActivity.this, url, reg, cs)));
        }
    }

    // ------------------------------------------------------------ datos

    /** Círculos: cada alerta encendida con distancia, más el radio de previsión. */
    private void enviarPosicionYZonas() {
        Location l = yo;
        if (l == null) return;
        js("posicion(" + l.getLatitude() + "," + l.getLongitude() + "," + Math.max(10, l.getAccuracy()) + ")");
        JSONArray z = new JSONArray();
        float mayor = 0;
        String[] colores = {"#16A34A", "#2563EB", "#9333EA", "#EA580C", "#0891B2", "#DB2777"};
        int i = 0;
        try {
            for (Alerta al : Alertas.cargar(this)) {
                if (!al.activa || al.sinLimite()) continue;
                JSONObject o = new JSONObject();
                o.put("km", al.radioKm);
                o.put("nombre", al.icono() + " " + al.nombre + " · " + Alerta.km(al.radioKm));
                o.put("color", colores[i++ % colores.length]);
                z.put(o);
                mayor = Math.max(mayor, al.radioKm);
            }
        } catch (Exception ignored) {}
        js("zonas(" + z + "," + Math.max(5, Math.min(60, mayor * 1.4)) + ")");
    }

    private double radioConsultaKm() {
        float mayor = 0;
        for (Alerta al : Alertas.cargar(this)) if (al.activa && !al.sinLimite()) mayor = Math.max(mayor, al.radioKm);
        return Math.max(20, Math.min(150, mayor * 2));
    }

    private void refrescar() throws Exception {
        Location l = yo;
        if (l == null) {
            ui.post(() -> js("actualizar([], 'Buscando tu ubicación…')"));
            return;
        }
        if (listo) ui.post(this::enviarPosicionYZonas);
        double radio = radioConsultaKm();
        JSONArray ac = descargar(l.getLatitude(), l.getLongitude(), (int) Math.ceil(radio / 1.852));
        List<Alerta> activas = new ArrayList<>();
        for (Alerta al : Alertas.cargar(this)) if (al.activa) activas.add(al);

        JSONArray salida = new JSONArray();
        int cumplen = 0;
        ultimos.clear();
        for (int i = 0; i < ac.length(); i++) {
            JSONObject a = ac.optJSONObject(i);
            if (a == null || !a.has("lat") || !a.has("lon")) continue;
            if ("ground".equals(a.optString("alt_baro"))) continue;
            String hex = a.optString("hex", "");
            ultimos.put(hex, a);

            float[] d = new float[1];
            Location.distanceBetween(l.getLatitude(), l.getLongitude(), a.getDouble("lat"), a.getDouble("lon"), d);
            Alerta.Aeronave av = new Alerta.Aeronave();
            av.distKm = d[0] / 1000.0;
            av.altM = VigilanciaService.altitudMetros(a);
            av.tipoCodigo = a.optString("t", "").trim().toUpperCase(Locale.ROOT);
            av.clase = Tipos.clase(this, a.optString("category", ""), av.tipoCodigo);
            av.heli = Tipos.HELI.equals(av.clase) || VigilanciaService.esHelicoptero(a);
            av.militar = (a.optInt("dbFlags", 0) & 1) != 0;
            String emerg = VigilanciaService.textoEmergencia(a.optString("squawk", "").trim(), a.optString("emergency", "none"));
            av.emergencia = emerg != null;
            av.matricula = a.optString("r", "").trim();
            av.indicativo = a.optString("flight", "").trim();
            av.squawk = a.optString("squawk", "").trim();
            av.servicio = Servicios.de(this, hex, av.matricula);

            StringBuilder nombresAlertas = new StringBuilder();
            for (Alerta al : activas) {
                if (al.coincideSinRuta(av)) {
                    if (nombresAlertas.length() > 0) nombresAlertas.append(", ");
                    nombresAlertas.append(al.nombre);
                }
            }
            if (nombresAlertas.length() > 0) cumplen++;

            JSONObject o = new JSONObject();
            o.put("hex", hex);
            o.put("lat", a.getDouble("lat"));
            o.put("lon", a.getDouble("lon"));
            o.put("nombre", !av.indicativo.isEmpty() ? av.indicativo : (!av.matricula.isEmpty() ? av.matricula : hex.toUpperCase(Locale.ROOT)));
            o.put("rumbo", a.optDouble("track", a.optDouble("true_heading", 0)));
            o.put("alt", av.altM);
            double gs = a.optDouble("gs", Double.NaN);
            o.put("vel", Double.isNaN(gs) ? -1 : Math.round(gs * 1.852));
            o.put("dist", Math.round(av.distKm * 10) / 10.0);
            o.put("heli", av.heli);
            o.put("reg", av.matricula);
            String desc = a.optString("desc", "").trim();
            if (desc.isEmpty()) {
                Tipos.Tipo t = Tipos.buscarCodigo(this, av.tipoCodigo);
                if (t != null) desc = t.nombre;
            }
            o.put("modelo", desc);
            o.put("oper", a.optString("ownOp", "").trim());
            if (!av.servicio.isEmpty()) o.put("serv", Servicios.legible(av.servicio));
            if (emerg != null) o.put("emerg", emerg);
            if (nombresAlertas.length() > 0) { o.put("cumple", true); o.put("alertas", nombresAlertas.toString()); }
            // Dónde estará dentro de 2 minutos si sigue recto
            double rumbo = a.optDouble("track", Double.NaN);
            if (!Double.isNaN(gs) && !Double.isNaN(rumbo) && gs > 30) {
                double km = gs * 1.852 / 3600.0 * 120;
                double lat2 = a.getDouble("lat") + km / 110.57 * Math.cos(Math.toRadians(rumbo));
                double lon2 = a.getDouble("lon") + km / (111.32 * Math.cos(Math.toRadians(a.getDouble("lat")))) * Math.sin(Math.toRadians(rumbo));
                o.put("fut", new JSONArray().put(lat2).put(lon2));
            }
            salida.put(o);
        }
        String hora = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
        String texto = salida.length() + " aeronaves en " + Math.round(radio) + " km · " + cumplen
                + " cumplen tus alertas · " + hora;
        final String datos = salida.toString();
        ui.post(() -> js("actualizar(" + datos + "," + JSONObject.quote(texto) + ")"));
    }

    private JSONArray descargar(double lat, double lon, int nm) throws Exception {
        Exception ultimo = null;
        for (int i = 0; i < BASES.length; i++) {
            String b = BASES[(base + i) % BASES.length];
            Long p = pausa.get(b);
            if (p != null && System.currentTimeMillis() < p) continue;
            String url = b.contains("adsb.fi")
                    ? String.format(Locale.US, "%slat/%.4f/lon/%.4f/dist/%d", b, lat, lon, nm)
                    : String.format(Locale.US, "%spoint/%.4f/%.4f/%d", b, lat, lon, nm);
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(8_000);
                c.setReadTimeout(10_000);
                c.setRequestProperty("User-Agent", "AvisosAviones/2.19 (Android; https://github.com/alexample/avisos-aviones)");
                int code = c.getResponseCode();
                if (code == 429 || code == 403) {
                    pausa.put(b, System.currentTimeMillis() + (code == 403 ? 30 * 60_000L : 30_000L));
                    ultimo = new Exception("HTTP " + code);
                    continue;
                }
                if (code != 200) throw new Exception("HTTP " + code);
                StringBuilder sb = new StringBuilder();
                try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"))) {
                    String linea;
                    while ((linea = r.readLine()) != null) sb.append(linea);
                }
                base = (base + i + 1) % BASES.length;
                JSONObject json = new JSONObject(sb.toString());
                JSONArray ac = json.optJSONArray("ac");
                if (ac == null) ac = json.optJSONArray("aircraft");
                return ac != null ? ac : new JSONArray();
            } catch (Exception e) {
                ultimo = e;
            }
        }
        final String msg = "Sin datos de los servidores (" + (ultimo != null ? ultimo.getMessage() : "?") + ")";
        ui.post(() -> js("document.getElementById('info').textContent=" + JSONObject.quote(msg)));
        throw ultimo != null ? ultimo : new Exception("sin datos");
    }
}
