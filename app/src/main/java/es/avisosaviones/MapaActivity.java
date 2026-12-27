package es.avisosaviones;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Mapa en directo a pantalla completa. */
public class MapaActivity extends Activity {

    private MapaVivo mapa;

    private int dp(float v) { return Ui.dp(this, v); }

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
        centrar.setOnClickListener(v -> mapa.centrar());
        barra.addView(centrar);
        raiz.addView(barra);
        WebView web = new WebView(this);
        raiz.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(raiz);
        Ui.ajustarABordes(raiz, barra);
        mapa = new MapaVivo(this, web, false);
    }

    @Override protected void onResume() { super.onResume(); mapa.alVolver(); }
    @Override protected void onPause() { super.onPause(); mapa.alSalir(); }
    @Override protected void onDestroy() { mapa.destruir(); super.onDestroy(); }
}
