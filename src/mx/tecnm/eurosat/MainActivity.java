package mx.tecnm.eurosat;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Bundle;
import android.text.Html;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final int PEDIR_MAPA = 1, PEDIR_GALERIA = 2;
    /** Umbral elegido en Ajustes (lo usa también el mapa). */
    static float umbralActual = 0.7f;

    // Mismos colores por clase que la app web (orden alfabético de EuroSAT)
    private static final String[][] COLORES = {
            {"AnnualCrop", "#E3A72F"}, {"Forest", "#1F6B3A"}, {"HerbaceousVegetation", "#8CC152"},
            {"Highway", "#7F8C8D"}, {"Industrial", "#8E5EA2"}, {"Pasture", "#C9D86B"},
            {"PermanentCrop", "#B5651D"}, {"Residential", "#D64545"}, {"River", "#3A8DDE"}, {"SeaLake", "#1B3F73"}};
    private static final int VERDE = Color.parseColor("#1F6B3A"), TEXTO = Color.parseColor("#1D2420"),
            SUAVE = Color.parseColor("#5E6A63"), LINEA = Color.parseColor("#E1E4DE"),
            GRIS = Color.parseColor("#C9CEC8"), FONDO_PISTA = Color.parseColor("#EEF0EB");

    private Clasificador.Config cfg;
    private Clasificador principal, cuantizado;
    private Bitmap imagenActual;
    private float umbral;

    // Vistas que cambian
    private LinearLayout tarjetaResultado, barras, comparacion;
    private ImageView vistaFoto, vistaRed;
    private View chip;
    private TextView txtClase, txtSub, txtModelo, txtUmbral, txtOrigen;
    private String origen;
    private Medidor medidor;
    private Switch swCuantizado;
    private ScrollView scroll;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            cfg = Clasificador.Config.leer(this);
            umbral = cfg.umbral;
            umbralActual = umbral;
            principal = new Clasificador(this, cfg, cfg.modeloPrincipal);
            Clasificador.compartido = principal;
            for (String m : cfg.modelos)
                if (!m.equals(cfg.modeloPrincipal)) {
                    try { cuantizado = new Clasificador(this, cfg, m); } catch (Exception ignorada) { }
                    break;
                }
        } catch (Exception e) {
            mostrarError("No se pudo cargar el modelo", e);
            return;
        }
        setContentView(construirPantalla());
        Intent in = getIntent();
        if (Intent.ACTION_SEND.equals(in.getAction())) {
            Uri u = in.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) { origen = "Imagen compartida"; cargarUri(u); }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (principal != null) principal.cerrar();
        if (cuantizado != null) cuantizado.cerrar();
    }

    // ------------------------------------------------------------------ pantalla

    private View construirPantalla() {
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Color.parseColor("#F4F5F1"));   // algunos Samsung ignoran el fondo del tema
        LinearLayout raiz = vertical();
        scroll.addView(raiz);

        // Encabezado
        LinearLayout enc = vertical();
        enc.setBackgroundColor(VERDE);
        enc.setPadding(dp(20), dp(22), dp(20), dp(22));
        enc.addView(texto("Cobertura del suelo con IA", 22, Color.WHITE, true));
        TextView sub = texto("Clasifica tu terreno con una CNN entrenada con imágenes del satélite Sentinel-2 (EuroSAT)", 13,
                Color.parseColor("#D7E8DC"), false);
        sub.setPadding(0, dp(4), 0, 0);
        enc.addView(sub);
        raiz.addView(enc);

        LinearLayout cuerpo = vertical();
        cuerpo.setPadding(dp(14), dp(14), dp(14), dp(24));
        raiz.addView(cuerpo);

        // 1 · Elegir imagen
        LinearLayout t1 = tarjeta(cuerpo);
        t1.addView(titulo("1 · Elige tu terreno"));
        LinearLayout botones = new LinearLayout(this);
        botones.setOrientation(LinearLayout.HORIZONTAL);
        Button cam = boton("Mapa satelital", true);
        Button gal = boton("Galería", false);
        cam.setOnClickListener(v -> abrirMapa());
        gal.setOnClickListener(v -> abrirGaleria());
        botones.addView(cam, new LinearLayout.LayoutParams(0, dp(48), 1));
        View esp = new View(this);
        botones.addView(esp, new LinearLayout.LayoutParams(dp(10), 1));
        botones.addView(gal, new LinearLayout.LayoutParams(0, dp(48), 1));
        t1.addView(botones);
        TextView ayuda = texto("Busca tu terreno en el mapa satelital (con GPS o coordenadas) y la red clasifica un recuadro "
                + "de 640 m × 640 m, la misma escala de EuroSAT. Galería: capturas de mapas satelitales.", 12, SUAVE, false);
        ayuda.setPadding(0, dp(10), 0, 0);
        t1.addView(ayuda);
        t1.addView(subtitulo("O prueba con un ejemplo de EuroSAT"));
        t1.addView(construirEjemplos());

        // 2 · Resultado
        tarjetaResultado = tarjeta(cuerpo);
        tarjetaResultado.setVisibility(View.GONE);
        tarjetaResultado.addView(titulo("2 · Resultado"));
        LinearLayout vistas = new LinearLayout(this);
        vistas.setOrientation(LinearLayout.HORIZONTAL);
        vistaFoto = imagen();
        vistaRed = imagen();
        vistas.addView(conPie(vistaFoto, "Imagen satelital"), new LinearLayout.LayoutParams(0, -2, 1));
        View e2 = new View(this);
        vistas.addView(e2, new LinearLayout.LayoutParams(dp(10), 1));
        vistas.addView(conPie(vistaRed, "Lo que ve la red (" + cfg.tam + " × " + cfg.tam + ")"),
                new LinearLayout.LayoutParams(0, -2, 1));
        tarjetaResultado.addView(vistas);
        txtOrigen = texto("", 12, SUAVE, false);
        txtOrigen.setPadding(0, dp(6), 0, 0);
        tarjetaResultado.addView(txtOrigen);

        LinearLayout ver = new LinearLayout(this);
        ver.setOrientation(LinearLayout.HORIZONTAL);
        ver.setGravity(Gravity.CENTER_VERTICAL);
        ver.setPadding(0, dp(16), 0, 0);
        chip = new View(this);
        ver.addView(chip, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout txts = vertical();
        txts.setPadding(dp(12), 0, 0, 0);
        txtClase = texto("", 22, TEXTO, true);
        txtSub = texto("", 14, SUAVE, false);
        txts.addView(txtClase);
        txts.addView(txtSub);
        ver.addView(txts, new LinearLayout.LayoutParams(0, -2, 1));
        tarjetaResultado.addView(ver);

        medidor = new Medidor();
        LinearLayout.LayoutParams lm = new LinearLayout.LayoutParams(-1, dp(26));
        lm.topMargin = dp(10);
        tarjetaResultado.addView(medidor, lm);

        tarjetaResultado.addView(subtitulo("Probabilidad por clase"));
        barras = vertical();
        tarjetaResultado.addView(barras);
        txtModelo = texto("", 12, SUAVE, false);
        txtModelo.setPadding(0, dp(10), 0, 0);
        tarjetaResultado.addView(txtModelo);
        comparacion = vertical();
        tarjetaResultado.addView(comparacion);
        if (cuantizado != null) {
            Button cmp = boton("Comparar modelo normal y cuantizado", false);
            cmp.setOnClickListener(v -> comparar());
            LinearLayout.LayoutParams lc = new LinearLayout.LayoutParams(-1, dp(46));
            lc.topMargin = dp(12);
            tarjetaResultado.addView(cmp, lc);
        }

        // 3 · Ajustes
        LinearLayout t3 = tarjeta(cuerpo);
        t3.addView(titulo("Ajustes"));
        txtUmbral = texto("", 14, TEXTO, false);
        t3.addView(txtUmbral);
        SeekBar sb = new SeekBar(this);
        sb.setMax(99);
        sb.setProgress(Math.round(umbral * 100));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean u) { umbral = p / 100f; umbralActual = umbral; pintarUmbral(); }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { if (imagenActual != null) clasificar(); }
        });
        t3.addView(sb);
        pintarUmbral();
        TextView expl = texto("Si la probabilidad más alta queda por debajo del umbral, la app responde "
                + "\"No concluyente\" en lugar de adivinar.", 12, SUAVE, false);
        expl.setPadding(0, 0, 0, dp(8));
        t3.addView(expl);
        if (cuantizado != null) {
            swCuantizado = new Switch(this);
            swCuantizado.setText("Usar modelo cuantizado (" + cuantizado.archivo + ", " + kb(cuantizado.bytes) + ")");
            swCuantizado.setTextSize(14);
            swCuantizado.setTextColor(TEXTO);
            swCuantizado.setPadding(0, dp(8), 0, dp(8));
            swCuantizado.setOnCheckedChangeListener((v, c) -> { if (imagenActual != null) clasificar(); });
            t3.addView(swCuantizado);
        }
        TextView info = texto("Modelo: " + cfg.nombre + "\nArchivo principal: " + principal.archivo + " ("
                + kb(principal.bytes) + ")", 12, SUAVE, false);
        info.setPadding(0, dp(8), 0, 0);
        t3.addView(info);

        // 4 · Acerca de
        LinearLayout t4 = tarjeta(cuerpo);
        t4.addView(titulo("Sobre el modelo"));
        TextView ac = texto("", 13, TEXTO, false);
        ac.setText(Html.fromHtml("Red neuronal convolucional de 3 bloques (24 234 parámetros) que clasifica una "
                + "imagen satelital en 10 coberturas del suelo.<br><br>"
                + "<b>En el teléfono se usa el modelo RGB</b> porque el mapa satelital solo trae rojo, verde y azul. "
                + "El modelo multiespectral (bandas B4–B8 y NDVI) se evalúa en Colab y en la app web.<br><br>"
                + "<b>Mapa satelital:</b> mosaico Sentinel-2 cloudless 2025 de EOX (s2maps.eu, licencia CC BY-NC-SA 4.0, "
                + "datos Copernicus modificados): el mismo satélite y la misma resolución (10 m) que EuroSAT. "
                + "El recuadro de 640 m clasifica la cobertura que domina en esa área; una parcela pequeña "
                + "puede quedar mezclada con lo que la rodea.<br><br>"
                + "<b>Limitaciones:</b> se entrenó con imágenes de Europa. Los cultivos de la Huasteca Potosina "
                + "(maíz, caña) pueden verse distintos. Clasificar el mapa necesita internet; los ejemplos y la "
                + "galería funcionan sin conexión."));
        ac.setLineSpacing(0, 1.2f);
        t4.addView(ac);
        TextView cred = texto("Datos: EuroSAT (Helber et al., 2019, licencia MIT) · Proyecto integrador, Tema 5 · TecNM",
                11, SUAVE, false);
        cred.setPadding(0, dp(12), 0, 0);
        t4.addView(cred);
        return scroll;
    }

    private View construirEjemplos() {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout fila = new LinearLayout(this);
        fila.setOrientation(LinearLayout.HORIZONTAL);
        hs.addView(fila);
        String[] archivos;
        try { archivos = getAssets().list("ejemplos"); } catch (Exception e) { archivos = new String[0]; }
        if (archivos == null) archivos = new String[0];
        java.util.Arrays.sort(archivos);
        for (String a : archivos) {
            try {
                InputStream in = getAssets().open("ejemplos/" + a);
                Bitmap bm = BitmapFactory.decodeStream(in);
                in.close();
                String clase = a.contains("_") ? a.substring(0, a.lastIndexOf('_')) : a;
                LinearLayout celda = vertical();
                celda.setGravity(Gravity.CENTER_HORIZONTAL);
                ImageView iv = new ImageView(this);
                BitmapDrawable d = new BitmapDrawable(getResources(), bm);
                d.setFilterBitmap(false);                          // píxeles nítidos
                iv.setImageDrawable(d);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setClipToOutline(true);
                iv.setBackground(redondeado(Color.parseColor("#EEEEEE"), 8));
                celda.addView(iv, new LinearLayout.LayoutParams(dp(72), dp(72)));
                TextView t = texto(nombreEs(clase), 10, SUAVE, false);
                t.setGravity(Gravity.CENTER);
                t.setMaxLines(2);
                celda.addView(t, new LinearLayout.LayoutParams(dp(76), -2));
                celda.setPadding(0, 0, dp(6), 0);
                celda.setOnClickListener(v -> { imagenActual = bm; origen = "Ejemplo de EuroSAT (no usado al entrenar)"; clasificar(); });
                fila.addView(celda);
            } catch (Exception ignorada) { }
        }
        return hs;
    }

    // ------------------------------------------------------------------ clasificar

    private void clasificar() {
        if (imagenActual == null) return;
        Clasificador c = (swCuantizado != null && swCuantizado.isChecked()) ? cuantizado : principal;
        Clasificador.Resultado r;
        try {
            r = c.clasificar(imagenActual);
        } catch (Exception e) {
            mostrarError("No se pudo clasificar la imagen", e);
            return;
        }
        comparacion.removeAllViews();
        tarjetaResultado.setVisibility(View.VISIBLE);
        BitmapDrawable df = new BitmapDrawable(getResources(), Clasificador.cuadrado(imagenActual));
        df.setFilterBitmap(false);
        vistaFoto.setImageDrawable(df);
        txtOrigen.setText(origen != null ? origen : "");
        txtOrigen.setVisibility(origen != null ? View.VISIBLE : View.GONE);
        BitmapDrawable d = new BitmapDrawable(getResources(), c.entradaRed(imagenActual));
        d.setFilterBitmap(false);
        vistaRed.setImageDrawable(d);

        boolean concluyente = r.confianza >= umbral;
        String clase = cfg.clasesEs[r.mejor];
        int color = concluyente ? color(cfg.clases[r.mejor]) : GRIS;
        chip.setBackground(redondeado(color, 10));
        txtClase.setText(concluyente ? clase : "No concluyente");
        txtClase.setTextColor(concluyente ? TEXTO : SUAVE);
        txtSub.setText(concluyente ? String.format(Locale.US, "Confianza %.1f %%", r.confianza * 100)
                : String.format(Locale.US, "La más probable es %s (%.1f %%), por debajo del umbral %.2f",
                clase, r.confianza * 100, umbral));
        medidor.poner(r.confianza, umbral, color);

        barras.removeAllViews();
        Integer[] orden = new Integer[r.probabilidades.length];
        for (int i = 0; i < orden.length; i++) orden[i] = i;
        final float[] p = r.probabilidades;
        java.util.Arrays.sort(orden, (a, b) -> Float.compare(p[b], p[a]));
        for (int i : orden) barras.addView(barra(cfg.clasesEs[i], p[i], color(cfg.clases[i])));
        txtModelo.setText(String.format(Locale.US, "%s · %.1f ms en este teléfono", r.modelo, r.ms));
        // Bajar hasta el resultado (la tarjeta está dentro de "cuerpo", que está dentro del ScrollView)
        scroll.post(() -> scroll.smoothScrollTo(0,
                ((View) tarjetaResultado.getParent()).getTop() + tarjetaResultado.getTop()));
    }

    private void comparar() {
        if (imagenActual == null || cuantizado == null) return;
        comparacion.removeAllViews();
        comparacion.addView(subtitulo("Normal contra cuantizado (promedio de 20 corridas)"));
        String[] clases = new String[2];
        Clasificador[] cs = {principal, cuantizado};
        for (int k = 0; k < 2; k++) {
            Clasificador c = cs[k];
            c.clasificar(imagenActual);                       // calentamiento
            double total = 0;
            Clasificador.Resultado r = null;
            for (int i = 0; i < 20; i++) { r = c.clasificar(imagenActual); total += r.ms; }
            clases[k] = cfg.clases[r.mejor];
            TextView t = texto("", 13, TEXTO, false);
            t.setText(Html.fromHtml(String.format(Locale.US, "<b>%s</b> · %s<br>%s, %.1f %% · %.2f ms",
                    c.archivo, kb(c.bytes), cfg.clasesEs[r.mejor], r.confianza * 100, total / 20)));
            t.setPadding(0, dp(4), 0, dp(4));
            comparacion.addView(t);
        }
        comparacion.addView(texto(clases[0].equals(clases[1]) ? "Los dos modelos predicen la misma clase."
                : "Los modelos predicen clases distintas para esta imagen.", 12, SUAVE, false));
    }

    // ------------------------------------------------------------------ mapa y galería

    private void abrirMapa() {
        startActivityForResult(new Intent(this, MapaActivity.class), PEDIR_MAPA);
    }

    private void abrirGaleria() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(i, "Elige una imagen"), PEDIR_GALERIA);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No hay una app de galería disponible", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int pedido, int resultado, Intent datos) {
        super.onActivityResult(pedido, resultado, datos);
        if (resultado != RESULT_OK) return;
        if (pedido == PEDIR_GALERIA && datos == null) return;
        if (pedido == PEDIR_MAPA && MapaActivity.recorte != null) {
            imagenActual = MapaActivity.recorte;
            origen = MapaActivity.descripcion;
            clasificar();
        } else if (pedido == PEDIR_GALERIA && datos.getData() != null) {
            origen = "Imagen de la galería";
            cargarUri(datos.getData());
        }
    }

    private void cargarUri(Uri u) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            InputStream in = getContentResolver().openInputStream(u);
            BitmapFactory.decodeStream(in, null, o);
            in.close();
            int m = 1;
            while (Math.max(o.outWidth, o.outHeight) / (m * 2) >= 1024) m *= 2;   // no cargar fotos enormes
            o = new BitmapFactory.Options();
            o.inSampleSize = m;
            in = getContentResolver().openInputStream(u);
            Bitmap bm = BitmapFactory.decodeStream(in, null, o);
            in.close();
            if (bm == null) throw new IllegalArgumentException("El archivo no es una imagen que Android pueda leer");
            in = getContentResolver().openInputStream(u);
            int giro = 0;
            try {
                int or = new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
                giro = or == 6 ? 90 : or == 3 ? 180 : or == 8 ? 270 : 0;
            } catch (Exception ignorada) { }
            in.close();
            if (giro != 0) {
                Matrix mx = new Matrix();
                mx.postRotate(giro);
                bm = Bitmap.createBitmap(bm, 0, 0, bm.getWidth(), bm.getHeight(), mx, true);
            }
            imagenActual = bm;
            clasificar();
        } catch (Exception e) {
            mostrarError("No se pudo abrir la imagen", e);
        }
    }

    // ------------------------------------------------------------------ ayudantes de interfaz

    private void pintarUmbral() {
        txtUmbral.setText(Html.fromHtml(String.format(Locale.US, "Umbral de confianza: <b>%.2f</b>", umbral)));
    }

    private View barra(String nombre, float p, int color) {
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.HORIZONTAL);
        f.setGravity(Gravity.CENTER_VERTICAL);
        f.setPadding(0, dp(3), 0, dp(3));
        TextView n = texto(nombre, 12, TEXTO, false);
        f.addView(n, new LinearLayout.LayoutParams(dp(128), -2));
        FrameLayout pista = new FrameLayout(this);
        pista.setBackground(redondeado(FONDO_PISTA, 99));
        View relleno = new View(this);
        relleno.setBackground(redondeado(color, 99));
        pista.addView(relleno, new FrameLayout.LayoutParams(0, -1));
        pista.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int w = Math.max(p > 0.001f ? dp(3) : 0, Math.round((r - l) * p));
            ViewGroup.LayoutParams lp = relleno.getLayoutParams();
            if (lp.width != w) { lp.width = w; relleno.post(() -> relleno.setLayoutParams(lp)); }
        });
        f.addView(pista, new LinearLayout.LayoutParams(0, dp(10), 1));
        TextView pc = texto(String.format(Locale.US, "%.1f %%", p * 100), 12, SUAVE, false);
        pc.setGravity(Gravity.END);
        f.addView(pc, new LinearLayout.LayoutParams(dp(54), -2));
        return f;
    }

    /** Barra de confianza con una marca vertical en el umbral. */
    private class Medidor extends View {
        float conf, umb;
        int color = VERDE;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Medidor() { super(MainActivity.this); }

        void poner(float c, float u, int col) { conf = c; umb = u; color = col; invalidate(); }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), y0 = dp(4), y1 = dp(12), r = dp(4);
            p.setColor(FONDO_PISTA);
            c.drawRoundRect(0, y0, w, y1, r, r, p);
            p.setColor(color);
            c.drawRoundRect(0, y0, Math.max(r * 2, w * conf), y1, r, r, p);
            p.setColor(TEXTO);
            float x = w * umb;
            c.drawRect(x - dp(1), 0, x + dp(1), y1 + dp(4), p);
            p.setColor(SUAVE);
            p.setTextSize(dp(10));
            String t = String.format(Locale.US, "umbral %.2f", umb);
            float tw = p.measureText(t);
            c.drawText(t, Math.min(Math.max(0, x - tw / 2), w - tw), getHeight() - dp(1), p);
        }
    }

    private LinearLayout tarjeta(LinearLayout padre) {
        LinearLayout t = vertical();
        GradientDrawable g = redondeado(Color.WHITE, 14);
        g.setStroke(dp(1), LINEA);
        t.setBackground(g);
        t.setPadding(dp(16), dp(16), dp(16), dp(16));
        t.setElevation(dp(1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        padre.addView(t, lp);
        return t;
    }

    private LinearLayout vertical() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private TextView texto(String s, float sp, int color, boolean negrita) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (negrita) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private TextView titulo(String s) {
        TextView t = texto(s, 17, TEXTO, true);
        t.setPadding(0, 0, 0, dp(12));
        return t;
    }

    private TextView subtitulo(String s) {
        TextView t = texto(s.toUpperCase(new Locale("es")), 11, SUAVE, true);
        t.setLetterSpacing(0.05f);
        t.setPadding(0, dp(16), 0, dp(8));
        return t;
    }

    private Button boton(String s, boolean primario) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(primario ? Color.WHITE : VERDE);
        GradientDrawable g = redondeado(primario ? VERDE : Color.WHITE, 10);
        if (!primario) g.setStroke(dp(1), LINEA);
        b.setBackground(g);
        b.setStateListAnimator(null);
        return b;
    }

    private ImageView imagen() {
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setAdjustViewBounds(true);
        iv.setClipToOutline(true);
        iv.setBackground(redondeado(Color.parseColor("#EEEEEE"), 10));
        return iv;
    }

    private View conPie(ImageView iv, String pie) {
        LinearLayout l = vertical();
        FrameLayout cuadro = new FrameLayout(this) {
            @Override
            protected void onMeasure(int w, int h) { super.onMeasure(w, w); }      // siempre cuadrado
        };
        cuadro.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        l.addView(cuadro, new LinearLayout.LayoutParams(-1, -2));
        TextView t = texto(pie, 11, SUAVE, false);
        t.setPadding(0, dp(4), 0, 0);
        l.addView(t);
        return l;
    }

    private GradientDrawable redondeado(int color, int radioDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radioDp));
        return g;
    }

    static int colorDe(String clase) {
        for (String[] c : COLORES) if (c[0].equals(clase)) return Color.parseColor(c[1]);
        return Color.GRAY;
    }

    private int color(String clase) {
        for (String[] c : COLORES) if (c[0].equals(clase)) return Color.parseColor(c[1]);
        return Color.GRAY;
    }

    private String nombreEs(String clase) {
        for (int i = 0; i < cfg.clases.length; i++) if (cfg.clases[i].equals(clase)) return cfg.clasesEs[i];
        return clase;
    }

    private static String kb(long bytes) {
        return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private void mostrarError(String titulo, Exception e) {
        new AlertDialog.Builder(this).setTitle(titulo)
                .setMessage(e.getClass().getSimpleName() + ": " + e.getMessage()
                        + "\n\nRevisa que assets/ tenga config.json y el modelo .tflite RGB que genera el notebook.")
                .setPositiveButton("Aceptar", null).show();
    }
}
