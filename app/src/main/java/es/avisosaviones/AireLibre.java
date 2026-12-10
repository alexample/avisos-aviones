package es.avisosaviones;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.GnssStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * ¿Estoy al aire libre o dentro de un edificio? Se averigua por la señal GPS:
 * al aire libre se ven muchos satélites con señal fuerte (≥ 30 dB-Hz); dentro, pocos y débiles.
 * Para gastar poco, el GPS solo se enciende ~20 s cada pocos minutos.
 */
final class AireLibre {

    static final String CLAVE_ACTIVO = "solo_aire_libre";
    private static final String ESTADO = "aire_estado";      // "fuera", "dentro" o ""
    private static final String HORA = "aire_hora";
    private static final String DETALLE = "aire_detalle";
    private static final String CONFIRMADA = "aire_confirmada"; // última vez que se dio por buena sin medir
    private static final String LAT = "aire_lat", LON = "aire_lon";
    private static final long REUSAR_MAX_MS = 30 * 60_000L;   // quieto: la medida vale hasta 30 min
    private static final float QUIETO_M = 100f;               // "no te has movido" = menos de 100 m
    private static final long MUESTRA_MS = 20_000L;
    static final long CADA_MS = 3 * 60_000L;                   // cada cuánto medir
    private static final long VALIDO_MS = 8 * 60_000L;         // una medida vale este tiempo

    private final Context c;
    private final LocationManager lm;
    private boolean midiendo = false;
    private final List<Float> mejores = new ArrayList<>();   // señal de los 4 mejores satélites, por lectura
    private int maxFuertes = 0, maxVistos = 0;

    AireLibre(Context c) {
        this.c = c.getApplicationContext();
        this.lm = c.getSystemService(LocationManager.class);
    }

    static boolean activo(Context c) { return Ajustes.prefs(c).getBoolean(CLAVE_ACTIVO, false); }
    static void activar(Context c, boolean on) { Ajustes.prefs(c).edit().putBoolean(CLAVE_ACTIVO, on).apply(); }

    /** ¿Hay que silenciar por estar dentro? (si no se sabe, no se silencia: mejor avisar de más) */
    static boolean dentro(Context c) {
        if (!activo(c)) return false;
        long hora = Math.max(Ajustes.prefs(c).getLong(HORA, 0), Ajustes.prefs(c).getLong(CONFIRMADA, 0));
        return "dentro".equals(Ajustes.prefs(c).getString(ESTADO, ""))
                && System.currentTimeMillis() - hora < VALIDO_MS;
    }

    /** "🌳 al aire libre (9 satélites fuertes, 36 dB) · hace 1 min" para mostrar. */
    static String descripcion(Context c) {
        String e = Ajustes.prefs(c).getString(ESTADO, "");
        long hora = Math.max(Ajustes.prefs(c).getLong(HORA, 0), Ajustes.prefs(c).getLong(CONFIRMADA, 0));
        if (hora == 0) return "sin medir todavía";
        long min = (System.currentTimeMillis() - hora) / 60_000L;
        String que = "fuera".equals(e) ? "🌳 al aire libre" : "dentro".equals(e) ? "🏢 en interior" : "❔ no está claro";
        return que + " (" + Ajustes.prefs(c).getString(DETALLE, "") + ") · " + (min < 1 ? "ahora" : "hace " + min + " min");
    }

    /**
     * ¿Hay que encender el GPS para medir? Para gastar poco:
     *  - con el wifi de casa no hace falta: estás dentro;
     *  - si no te has movido desde la última medida (ubicación por red, que ya se tiene), vale la anterior hasta 30 min.
     */
    static boolean toca(Context c, Location yo) {
        if (!activo(c)) return false;
        long ahora = System.currentTimeMillis();
        long ultima = Math.max(Ajustes.prefs(c).getLong(HORA, 0), Ajustes.prefs(c).getLong(CONFIRMADA, 0));
        if (ahora - ultima < CADA_MS) return false;

        if (Casa.enCasa(c)) {
            Ajustes.prefs(c).edit().putString(ESTADO, "dentro").putString(DETALLE, "wifi de casa, sin usar GPS")
                    .putLong(HORA, ahora).apply();
            return false;
        }
        String estado = Ajustes.prefs(c).getString(ESTADO, "");
        long medida = Ajustes.prefs(c).getLong(HORA, 0);
        if (yo != null && !estado.isEmpty() && ahora - medida < REUSAR_MAX_MS && Ajustes.prefs(c).contains(LAT)) {
            float[] d = new float[1];
            Location.distanceBetween(yo.getLatitude(), yo.getLongitude(),
                    Ajustes.prefs(c).getFloat(LAT, 0), Ajustes.prefs(c).getFloat(LON, 0), d);
            if (d[0] < QUIETO_M) {
                Ajustes.prefs(c).edit().putLong(CONFIRMADA, ahora).apply();
                Depuracion.log(c, "aire libre", "sin moverte (" + Math.round(d[0]) + " m): sigue " + descripcion(c));
                return false;
            }
        }
        return true;
    }

    private final GnssStatus.Callback estado = new GnssStatus.Callback() {
        @Override public void onSatelliteStatusChanged(GnssStatus s) {
            List<Float> senales = new ArrayList<>();
            int fuertes = 0;
            for (int i = 0; i < s.getSatelliteCount(); i++) {
                float cn0 = s.getCn0DbHz(i);
                if (cn0 <= 0) continue;
                senales.add(cn0);
                if (cn0 >= 30) fuertes++;
            }
            Collections.sort(senales, Collections.reverseOrder());
            float suma = 0;
            int n = Math.min(4, senales.size());
            for (int i = 0; i < n; i++) suma += senales.get(i);
            mejores.add(n == 0 ? 0f : suma / n);
            maxFuertes = Math.max(maxFuertes, fuertes);
            maxVistos = Math.max(maxVistos, senales.size());
        }
    };

    private final LocationListener nada = new LocationListener() {
        @Override public void onLocationChanged(Location l) {}
        @Override public void onStatusChanged(String p, int s, Bundle b) {}
        @Override public void onProviderEnabled(String p) {}
        @Override public void onProviderDisabled(String p) {}
    };

    /** Enciende el GPS unos segundos, mide la señal y guarda el resultado. */
    void medir(Handler h, Location yo) {
        if (midiendo) return;
        if (yo != null) {
            Ajustes.prefs(c).edit().putFloat(LAT, (float) yo.getLatitude()).putFloat(LON, (float) yo.getLongitude()).apply();
        }
        if (c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                || !lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            guardar("", "GPS no disponible");
            return;
        }
        midiendo = true;
        mejores.clear();
        maxFuertes = 0;
        maxVistos = 0;
        try {
            lm.registerGnssStatusCallback(estado, h);
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, nada, h.getLooper());
        } catch (SecurityException e) {
            midiendo = false;
            return;
        }
        h.postDelayed(this::terminar, MUESTRA_MS);
    }

    private void terminar() {
        try { lm.unregisterGnssStatusCallback(estado); } catch (Exception ignored) {}
        try { lm.removeUpdates(nada); } catch (Exception ignored) {}
        midiendo = false;

        // Se usa la mejor lectura (el GPS tarda unos segundos en "ver" los satélites)
        float mejor = 0;
        for (float m : mejores) mejor = Math.max(mejor, m);
        String detalle = String.format(Locale.getDefault(), "%d satélites fuertes de %d, %.0f dB", maxFuertes, maxVistos, mejor);
        String e;
        if (mejores.isEmpty()) {
            e = "dentro"; // ni un satélite en 20 s: casi seguro bajo techo
            detalle = "sin satélites";
        } else if (mejor >= 30 && maxFuertes >= 4) {
            e = "fuera";
        } else if (mejor < 25 || maxFuertes <= 1) {
            e = "dentro";
        } else {
            e = ""; // ventana, balcón, calle estrecha…: no se sabe
        }
        guardar(e, detalle);
        Depuracion.log(c, "aire libre", descripcion(c));
    }

    private void guardar(String e, String detalle) {
        Ajustes.prefs(c).edit().putString(ESTADO, e).putString(DETALLE, detalle)
                .putLong(HORA, System.currentTimeMillis()).remove(CONFIRMADA).apply();
    }
}
