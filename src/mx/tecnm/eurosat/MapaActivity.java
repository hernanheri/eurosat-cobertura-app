package mx.tecnm.eurosat;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Mapa satelital Sentinel-2 (mosaico "cloudless" de EOX) para elegir un terreno.
 *
 * El recuadro del centro mide 640 m × 640 m: lo mismo que cubre una imagen de EuroSAT (64 px a 10 m por píxel).
 * Al clasificar, ese recuadro se recorta SIEMPRE del zoom 14 (≈ 9 m por píxel), sin importar el zoom con
 * que se esté viendo el mapa, para que la red reciba la imagen a la escala con la que se entrenó.
 */
public class MapaActivity extends Activity {

    /** Imagen recortada que se devuelve a MainActivity (un Bitmap pequeño, ~72 × 72 px). */
    static Bitmap recorte;
    static String descripcion;
    static double latRecorte, lonRecorte;

    private static final String CAPA = "s2cloudless-2025_3857";
    private static final String URL_TESELA = "https://tiles.maps.eox.at/wmts/1.0.0/" + CAPA + "/default/g/%d/%d/%d.jpg";
    private static final String ATRIBUCION = "Sentinel-2 cloudless 2025 · s2maps.eu, EOX IT Services (datos Copernicus modificados)";
    private static final int TESELA = 256, ZOOM_CLASIFICAR = 14, ZOOM_MIN = 5, ZOOM_MAX = 16;
    private static final double LADO_M = 640.0;                    // lado de una imagen EuroSAT
    private static final int CUADRICULA = 5;                       // "Cobertura alrededor": 5 × 5 recuadros
    private static final int VERDE = Color.parseColor("#1F6B3A");

    private final LruCache<String, Bitmap> memoria = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };
    private final Set<String> pidiendo = new HashSet<>();
    private final ExecutorService red = Executors.newFixedThreadPool(4);
    private final Handler ui = new Handler(Looper.getMainLooper());

    // Centro del mapa en coordenadas "mundo" (0..1) y zoom con fracción (para el pellizco)
    private double cx, cy, zoom = 14;
    /** Píxeles de pantalla por píxel de tesela: en pantallas densas las teselas se ven al tamaño de un mapa normal. */
    private double esc = 1;
    private Mapa mapa;
    private TextView txtCoord;
    private ProgressBar cargando;
    private Button btnClasificar, btnCobertura;

    // Resultado de "Cobertura alrededor": clases por celda, en coordenadas mundo
    private int[][] celdaClase;
    private float[][] celdaConf;
    private double celdaX0, celdaY0, celdaLado;     // esquina superior izquierda y lado de cada celda (mundo)
    private TextView leyenda;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // Centro inicial: Ciudad Valles, S.L.P.
        double lat = getIntent().getDoubleExtra("lat", 21.987), lon = getIntent().getDoubleExtra("lon", -99.011);
        cx = lonAX(lon); cy = latAY(lat);
        esc = Math.max(1, getResources().getDisplayMetrics().density / 1.5);
        setContentView(construir());
        actualizarTexto();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        red.shutdownNow();
    }

    // ------------------------------------------------------------------ interfaz

    private View construir() {
        LinearLayout raiz = new LinearLayout(this);
        raiz.setOrientation(LinearLayout.VERTICAL);
        raiz.setBackgroundColor(Color.parseColor("#F4F5F1"));
        raiz.setFocusableInTouchMode(true);                      // que el cuadro de coordenadas no tome el foco
        raiz.requestFocus();

        // Barra superior: volver, título y búsqueda por coordenadas
        LinearLayout barra = new LinearLayout(this);
        barra.setOrientation(LinearLayout.VERTICAL);
        barra.setBackgroundColor(VERDE);
        barra.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout fila = new LinearLayout(this);
        fila.setGravity(Gravity.CENTER_VERTICAL);
        TextView volver = texto("←", 24, Color.WHITE);
        volver.setPadding(0, 0, dp(14), 0);
        volver.setOnClickListener(v -> finish());
        fila.addView(volver);
        LinearLayout tit = new LinearLayout(this);
        tit.setOrientation(LinearLayout.VERTICAL);
        tit.addView(texto("Busca tu terreno", 19, Color.WHITE));
        tit.addView(texto("Mueve el mapa hasta que tu terreno quede dentro del recuadro", 12,
                Color.parseColor("#D7E8DC")));
        fila.addView(tit, new LinearLayout.LayoutParams(0, -2, 1));
        barra.addView(fila);

        LinearLayout busca = new LinearLayout(this);
        busca.setGravity(Gravity.CENTER_VERTICAL);
        busca.setPadding(0, dp(10), 0, 0);
        EditText coord = new EditText(this);
        coord.setHint("Coordenadas: 21.987, -99.011");
        coord.setHintTextColor(Color.parseColor("#7C8A81"));
        coord.setTextColor(Color.parseColor("#1D2420"));
        coord.setTextSize(14);
        coord.setSingleLine(true);
        coord.setImeOptions(EditorInfo.IME_ACTION_GO);
        coord.setPadding(dp(12), dp(8), dp(12), dp(8));
        coord.setBackground(redondeado(Color.WHITE, 8));
        Runnable ir = () -> irACoordenadas(coord.getText().toString());
        coord.setOnEditorActionListener((v, a, e) -> { ir.run(); return true; });
        busca.addView(coord, new LinearLayout.LayoutParams(0, dp(42), 1));
        Button btnIr = botonChico("Ir", Color.WHITE, VERDE);
        btnIr.setOnClickListener(v -> ir.run());
        LinearLayout.LayoutParams lpi = new LinearLayout.LayoutParams(dp(52), dp(42));
        lpi.leftMargin = dp(8);
        busca.addView(btnIr, lpi);
        Button gps = botonChico("Mi ubicación", Color.WHITE, VERDE);
        gps.setOnClickListener(v -> pedirUbicacion());
        LinearLayout.LayoutParams lpg = new LinearLayout.LayoutParams(-2, dp(42));
        lpg.leftMargin = dp(8);
        busca.addView(gps, lpg);
        barra.addView(busca);
        raiz.addView(barra);

        // Mapa con botones de zoom encima
        FrameLayout marco = new FrameLayout(this);
        mapa = new Mapa();
        marco.addView(mapa, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout zooms = new LinearLayout(this);
        zooms.setOrientation(LinearLayout.VERTICAL);
        Button mas = botonChico("+", VERDE, Color.WHITE), menos = botonChico("−", VERDE, Color.WHITE);
        mas.setTextSize(22); menos.setTextSize(22);
        mas.setOnClickListener(v -> cambiarZoom(1));
        menos.setOnClickListener(v -> cambiarZoom(-1));
        zooms.addView(mas, new LinearLayout.LayoutParams(dp(48), dp(48)));
        View sep = new View(this);
        zooms.addView(sep, new LinearLayout.LayoutParams(1, dp(8)));
        zooms.addView(menos, new LinearLayout.LayoutParams(dp(48), dp(48)));
        FrameLayout.LayoutParams lpz = new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.TOP);
        lpz.setMargins(0, dp(12), dp(12), 0);
        marco.addView(zooms, lpz);
        cargando = new ProgressBar(this);
        cargando.setVisibility(View.GONE);
        marco.addView(cargando, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER));
        leyenda = texto("", 12, Color.parseColor("#1D2420"));
        leyenda.setBackground(redondeado(Color.argb(235, 255, 255, 255), 8));
        leyenda.setPadding(dp(10), dp(8), dp(10), dp(8));
        leyenda.setVisibility(View.GONE);
        FrameLayout.LayoutParams lpl = new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.TOP);
        lpl.setMargins(dp(12), dp(12), 0, 0);
        marco.addView(leyenda, lpl);
        TextView atrib = texto(ATRIBUCION, 9, Color.WHITE);
        atrib.setBackgroundColor(Color.argb(120, 0, 0, 0));
        atrib.setPadding(dp(6), dp(2), dp(6), dp(2));
        marco.addView(atrib, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END));
        raiz.addView(marco, new LinearLayout.LayoutParams(-1, 0, 1));

        // Parte inferior: coordenadas y acciones
        LinearLayout abajo = new LinearLayout(this);
        abajo.setOrientation(LinearLayout.VERTICAL);
        abajo.setPadding(dp(14), dp(10), dp(14), dp(14));
        abajo.setBackgroundColor(Color.WHITE);
        txtCoord = texto("", 12, Color.parseColor("#5E6A63"));
        txtCoord.setPadding(0, 0, 0, dp(8));
        abajo.addView(txtCoord);
        LinearLayout acciones = new LinearLayout(this);
        btnClasificar = botonGrande("Clasificar terreno", true);
        btnClasificar.setOnClickListener(v -> clasificarCentro());
        btnCobertura = botonGrande("Cobertura alrededor", false);
        btnCobertura.setOnClickListener(v -> coberturaAlrededor());
        acciones.addView(btnClasificar, new LinearLayout.LayoutParams(0, dp(50), 1));
        View e = new View(this);
        acciones.addView(e, new LinearLayout.LayoutParams(dp(10), 1));
        acciones.addView(btnCobertura, new LinearLayout.LayoutParams(0, dp(50), 1));
        abajo.addView(acciones);
        raiz.addView(abajo);
        return raiz;
    }

    private void actualizarTexto() {
        txtCoord.setText(String.format(Locale.US, "Centro: %.5f, %.5f · recuadro de 640 m × 640 m (como EuroSAT) · zoom %d",
                yALat(cy), xALon(cx), (int) Math.round(zoom)));
    }

    // ------------------------------------------------------------------ el mapa

    private class Mapa extends View {
        final Paint pTesela = new Paint(Paint.FILTER_BITMAP_FLAG);
        final Paint pMarco = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint pSombra = new Paint();
        final Paint pCelda = new Paint();
        final Paint pTexto = new Paint(Paint.ANTI_ALIAS_FLAG);
        final ScaleGestureDetector pellizco;
        float ultX, ultY;
        boolean arrastrando;

        Mapa() {
            super(MapaActivity.this);
            setBackgroundColor(Color.parseColor("#2B3A33"));
            pMarco.setStyle(Paint.Style.STROKE);
            pMarco.setStrokeWidth(dp(2.5f));
            pMarco.setColor(Color.WHITE);
            pSombra.setColor(Color.argb(70, 0, 0, 0));
            pTexto.setColor(Color.WHITE);
            pTexto.setTextSize(dp(12));
            pTexto.setShadowLayer(dp(2), 0, 0, Color.BLACK);
            pellizco = new ScaleGestureDetector(MapaActivity.this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(ScaleGestureDetector d) {
                    zoom = Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, zoom + Math.log(d.getScaleFactor()) / Math.log(2)));
                    actualizarTexto(); invalidate(); return true;
                }
            });
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            pellizco.onTouchEvent(e);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    ultX = e.getX(); ultY = e.getY(); arrastrando = true; break;
                case MotionEvent.ACTION_POINTER_DOWN:
                    arrastrando = false; break;
                case MotionEvent.ACTION_MOVE:
                    if (arrastrando && !pellizco.isInProgress() && e.getPointerCount() == 1) {
                        double mundo = TESELA * esc * Math.pow(2, zoom);
                        cx -= (e.getX() - ultX) / mundo;
                        cy -= (e.getY() - ultY) / mundo;
                        cy = Math.max(0, Math.min(1, cy));
                        cx = (cx % 1 + 1) % 1;
                        actualizarTexto(); invalidate();
                    }
                    ultX = e.getX(); ultY = e.getY(); break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    arrastrando = false; break;
            }
            return true;
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            int z = (int) Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, Math.floor(zoom + 0.0001)));
            double escala = esc * Math.pow(2, zoom - z);           // densidad de pantalla y zoom fraccionario
            double mundoZ = TESELA * Math.pow(2, z);
            double izq = cx * mundoZ - w / 2.0 / escala, arr = cy * mundoZ - h / 2.0 / escala;
            int t0x = (int) Math.floor(izq / TESELA), t0y = (int) Math.floor(arr / TESELA);
            int t1x = (int) Math.floor((izq + w / escala) / TESELA), t1y = (int) Math.floor((arr + h / escala) / TESELA);
            int n = 1 << z;
            for (int ty = t0y; ty <= t1y; ty++) {
                if (ty < 0 || ty >= n) continue;
                for (int tx = t0x; tx <= t1x; tx++) {
                    Bitmap b = tesela(z, ((tx % n) + n) % n, ty, true);
                    float x = (float) ((tx * TESELA - izq) * escala), y = (float) ((ty * TESELA - arr) * escala);
                    RectF dst = new RectF(x, y, x + (float) (TESELA * escala), y + (float) (TESELA * escala));
                    if (b != null) c.drawBitmap(b, null, dst, pTesela);
                    else if (z > ZOOM_MIN) {                        // mientras carga, usar la tesela de menor zoom
                        Bitmap p = tesela(z - 1, (((tx >> 1) % (n >> 1)) + (n >> 1)) % (n >> 1), ty >> 1, false);
                        if (p != null) {
                            int sx = (tx & 1) * 128, sy = (ty & 1) * 128;
                            c.drawBitmap(p, new Rect(sx, sy, sx + 128, sy + 128), dst, pTesela);
                        }
                    }
                }
            }
            double mundo = TESELA * esc * Math.pow(2, zoom);

            // Cuadrícula de "Cobertura alrededor"
            if (celdaClase != null) {
                for (int i = 0; i < celdaClase.length; i++)
                    for (int j = 0; j < celdaClase[i].length; j++) {
                        float x0 = (float) ((celdaX0 + j * celdaLado - cx) * mundo + w / 2.0);
                        float y0 = (float) ((celdaY0 + i * celdaLado - cy) * mundo + h / 2.0);
                        float l = (float) (celdaLado * mundo);
                        boolean ok = celdaConf[i][j] >= MainActivity.umbralActual;
                        pCelda.setColor(ok ? MainActivity.colorDe(Clasificador.compartido.cfg.clases[celdaClase[i][j]])
                                : Color.LTGRAY);
                        pCelda.setAlpha(ok ? 120 : 70);
                        c.drawRect(x0, y0, x0 + l, y0 + l, pCelda);
                    }
            }

            // Recuadro central de 640 m (a la latitud del centro)
            float lado = (float) (ladoMundo(yALat(cy)) * mundo);
            float x0 = w / 2f - lado / 2, y0 = h / 2f - lado / 2;
            if (celdaClase == null) {                              // oscurecer lo de afuera
                c.drawRect(0, 0, w, y0, pSombra);
                c.drawRect(0, y0 + lado, w, h, pSombra);
                c.drawRect(0, y0, x0, y0 + lado, pSombra);
                c.drawRect(x0 + lado, y0, w, y0 + lado, pSombra);
            }
            pMarco.setPathEffect(lado < dp(24) ? null : new DashPathEffect(new float[]{dp(10), dp(6)}, 0));
            c.drawRect(x0, y0, x0 + lado, y0 + lado, pMarco);
            if (lado > dp(60)) c.drawText("640 m", x0 + dp(6), y0 - dp(6), pTexto);
            else if (lado < dp(12)) {
                c.drawLine(w / 2f - dp(14), h / 2f, w / 2f + dp(14), h / 2f, pMarco);
                c.drawLine(w / 2f, h / 2f - dp(14), w / 2f, h / 2f + dp(14), pMarco);
            }
        }
    }

    private void cambiarZoom(int d) {
        zoom = Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, Math.round(zoom) + d));
        actualizarTexto();
        mapa.invalidate();
    }

    // ------------------------------------------------------------------ teselas (memoria → disco → internet)

    private Bitmap tesela(int z, int x, int y, boolean pedir) {
        String k = z + "/" + y + "/" + x;
        Bitmap b = memoria.get(k);
        if (b != null || !pedir) return b;
        synchronized (pidiendo) {
            if (pidiendo.contains(k)) return null;
            pidiendo.add(k);
        }
        red.execute(() -> {
            Bitmap t = descargar(z, x, y);
            synchronized (pidiendo) { pidiendo.remove(k); }
            if (t != null) { memoria.put(k, t); ui.post(mapa::invalidate); }
        });
        return null;
    }

    /** Descarga (o lee del disco) una tesela. Se llama desde un hilo de fondo. */
    private Bitmap descargar(int z, int x, int y) {
        File f = new File(getCacheDir(), "teselas/" + CAPA + "/" + z + "_" + y + "_" + x + ".jpg");
        try {
            if (f.exists()) {
                Bitmap b = BitmapFactory.decodeFile(f.getPath());
                if (b != null) return b;
            }
            HttpURLConnection con = (HttpURLConnection) new URL(String.format(Locale.US, URL_TESELA, z, y, x)).openConnection();
            con.setConnectTimeout(15000);
            con.setReadTimeout(20000);
            con.setRequestProperty("User-Agent", "CoberturaIA/1.0 (proyecto escolar TecNM)");
            if (con.getResponseCode() != 200) return null;
            InputStream in = con.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            byte[] datos = out.toByteArray();
            Bitmap b = BitmapFactory.decodeByteArray(datos, 0, datos.length);
            if (b != null) {                                         // guardar en disco: ahorra datos móviles
                f.getParentFile().mkdirs();
                FileOutputStream fo = new FileOutputStream(f);
                fo.write(datos);
                fo.close();
            }
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Recorta del zoom 14 un cuadrado de lado (en coordenadas mundo) centrado en (mx, my).
     * Devuelve un Bitmap de ~72 × 72 px (≈ 9 m por píxel en el sur de México). Hilo de fondo.
     */
    private Bitmap recortar(double mx, double my, double ladoM) throws Exception {
        int z = ZOOM_CLASIFICAR;
        double mundoZ = TESELA * Math.pow(2, z);
        int lado = (int) Math.round(ladoM * mundoZ);
        int px0 = (int) Math.round(mx * mundoZ - lado / 2.0), py0 = (int) Math.round(my * mundoZ - lado / 2.0);
        Bitmap salida = Bitmap.createBitmap(lado, lado, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(salida);
        int n = 1 << z;
        for (int ty = Math.floorDiv(py0, TESELA); ty <= Math.floorDiv(py0 + lado - 1, TESELA); ty++)
            for (int tx = Math.floorDiv(px0, TESELA); tx <= Math.floorDiv(px0 + lado - 1, TESELA); tx++) {
                String k = z + "/" + ty + "/" + ((tx % n) + n) % n;
                Bitmap t = memoria.get(k);
                if (t == null) {
                    t = descargar(z, ((tx % n) + n) % n, ty);
                    if (t == null) throw new Exception("No se pudo descargar la imagen satelital. Revisa tu conexión a internet.");
                    memoria.put(k, t);
                }
                c.drawBitmap(t, tx * TESELA - px0, ty * TESELA - py0, null);
            }
        return salida;
    }

    // ------------------------------------------------------------------ acciones

    private void clasificarCentro() {
        ocupado(true);
        final double mx = cx, my = cy, lat = yALat(cy), lon = xALon(cx);
        red.execute(() -> {
            try {
                Bitmap b = recortar(mx, my, ladoMundo(lat));
                ui.post(() -> {
                    recorte = b;
                    latRecorte = lat;
                    lonRecorte = lon;
                    descripcion = String.format(Locale.US, "Terreno en %.5f, %.5f · 640 m × 640 m · Sentinel-2 cloudless 2025 (EOX)",
                            lat, lon);
                    setResult(RESULT_OK);
                    finish();
                });
            } catch (Exception e) {
                ui.post(() -> { ocupado(false); Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show(); });
            }
        });
    }

    /** Clasifica una cuadrícula de 5 × 5 recuadros de 640 m alrededor del centro (≈ 3.2 km × 3.2 km). */
    private void coberturaAlrededor() {
        Clasificador cl = Clasificador.compartido;
        if (cl == null) return;
        ocupado(true);
        final double lado = ladoMundo(yALat(cy));
        final double x0 = cx - lado * CUADRICULA / 2.0, y0 = cy - lado * CUADRICULA / 2.0;
        red.execute(() -> {
            try {
                Bitmap todo = recortar(cx, cy, lado * CUADRICULA);
                int[][] clase = new int[CUADRICULA][CUADRICULA];
                float[][] conf = new float[CUADRICULA][CUADRICULA];
                int[] conteo = new int[cl.cfg.clases.length];
                int dudosas = 0;
                double paso = todo.getWidth() / (double) CUADRICULA;
                for (int i = 0; i < CUADRICULA; i++)
                    for (int j = 0; j < CUADRICULA; j++) {
                        int a = (int) Math.round(j * paso), b = (int) Math.round(i * paso);
                        int l = (int) Math.round((j + 1) * paso) - a;
                        Clasificador.Resultado r = cl.clasificar(Bitmap.createBitmap(todo, a, b, l, l));
                        clase[i][j] = r.mejor;
                        conf[i][j] = r.confianza;
                        if (r.confianza >= MainActivity.umbralActual) conteo[r.mejor]++; else dudosas++;
                    }
                StringBuilder sb = new StringBuilder("Cobertura en ≈3.2 km × 3.2 km\n");
                Integer[] orden = new Integer[conteo.length];
                for (int k = 0; k < orden.length; k++) orden[k] = k;
                java.util.Arrays.sort(orden, (p, q) -> conteo[q] - conteo[p]);
                int total = CUADRICULA * CUADRICULA;
                for (int k : orden)
                    if (conteo[k] > 0)
                        sb.append(String.format(Locale.US, "■ %s  %d %%\n", cl.cfg.clasesEs[k], Math.round(100f * conteo[k] / total)));
                if (dudosas > 0) sb.append(String.format(Locale.US, "□ No concluyente  %d %%", Math.round(100f * dudosas / total)));
                final String texto = sb.toString().trim();
                ui.post(() -> {
                    celdaClase = clase; celdaConf = conf; celdaX0 = x0; celdaY0 = y0; celdaLado = lado;
                    pintarLeyenda(texto, cl);
                    zoom = 13;
                    actualizarTexto();
                    ocupado(false);
                    mapa.invalidate();
                });
            } catch (Exception e) {
                ui.post(() -> { ocupado(false); Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show(); });
            }
        });
    }

    private void pintarLeyenda(String texto, Clasificador cl) {
        android.text.SpannableStringBuilder s = new android.text.SpannableStringBuilder();
        for (String linea : texto.split("\n")) {
            int ini = s.length();
            s.append(linea).append("\n");
            if (linea.startsWith("■")) {
                String nombre = linea.substring(2, linea.lastIndexOf("  "));
                for (int k = 0; k < cl.cfg.clasesEs.length; k++)
                    if (cl.cfg.clasesEs[k].equals(nombre))
                        s.setSpan(new android.text.style.ForegroundColorSpan(MainActivity.colorDe(cl.cfg.clases[k])),
                                ini, ini + 1, 0);
            } else if (!linea.startsWith("□")) {
                s.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), ini, s.length() - 1, 0);
            }
        }
        leyenda.setText(s.subSequence(0, s.length() - 1));
        leyenda.setVisibility(View.VISIBLE);
        leyenda.setOnClickListener(v -> { celdaClase = null; leyenda.setVisibility(View.GONE); mapa.invalidate(); });
        Toast.makeText(this, "Toca la leyenda para quitar la cuadrícula", Toast.LENGTH_SHORT).show();
    }

    private void ocupado(boolean si) {
        cargando.setVisibility(si ? View.VISIBLE : View.GONE);
        btnClasificar.setEnabled(!si);
        btnCobertura.setEnabled(!si);
    }

    private void irACoordenadas(String t) {
        String[] p = t.replace(";", ",").trim().split("[,\\s]+");
        try {
            double lat = Double.parseDouble(p[0]), lon = Double.parseDouble(p[1]);
            if (Math.abs(lat) > 85 || Math.abs(lon) > 180) throw new NumberFormatException();
            centrar(lat, lon);
        } catch (Exception e) {
            Toast.makeText(this, "Escribe latitud y longitud, por ejemplo: 21.987, -99.011", Toast.LENGTH_LONG).show();
        }
    }

    private void centrar(double lat, double lon) {
        cx = lonAX(lon); cy = latAY(lat);
        zoom = Math.max(zoom, 14);
        celdaClase = null;
        leyenda.setVisibility(View.GONE);
        actualizarTexto();
        mapa.invalidate();
    }

    // ------------------------------------------------------------------ GPS

    private void pedirUbicacion() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, 7);
            return;
        }
        LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        Location mejor = null;
        try {
            for (String prov : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(prov);
                if (l != null && (mejor == null || l.getTime() > mejor.getTime())) mejor = l;
            }
        } catch (SecurityException ignorada) { }
        if (mejor != null && System.currentTimeMillis() - mejor.getTime() < 10 * 60 * 1000) {
            centrar(mejor.getLatitude(), mejor.getLongitude());
            return;
        }
        String prov = lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ? LocationManager.GPS_PROVIDER
                : lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ? LocationManager.NETWORK_PROVIDER : null;
        if (prov == null) {
            Toast.makeText(this, "Activa la ubicación del teléfono", Toast.LENGTH_LONG).show();
            if (mejor != null) centrar(mejor.getLatitude(), mejor.getLongitude());
            return;
        }
        Toast.makeText(this, "Buscando tu ubicación…", Toast.LENGTH_SHORT).show();
        try {
            lm.requestSingleUpdate(prov, new LocationListener() {
                public void onLocationChanged(Location l) { centrar(l.getLatitude(), l.getLongitude()); }
                public void onStatusChanged(String p, int s, Bundle e) { }
                public void onProviderEnabled(String p) { }
                public void onProviderDisabled(String p) { }
            }, Looper.getMainLooper());
        } catch (SecurityException ignorada) { }
    }

    @Override
    public void onRequestPermissionsResult(int pedido, String[] permisos, int[] resultados) {
        if (resultados.length > 0 && resultados[0] == PackageManager.PERMISSION_GRANTED) pedirUbicacion();
        else Toast.makeText(this, "Sin permiso de ubicación: mueve el mapa o escribe las coordenadas", Toast.LENGTH_LONG).show();
    }

    // ------------------------------------------------------------------ coordenadas (Web Mercator)

    static double lonAX(double lon) { return (lon + 180) / 360; }
    static double latAY(double lat) {
        double s = Math.sin(Math.toRadians(lat));
        return 0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI);
    }
    static double xALon(double x) { return x * 360 - 180; }
    static double yALat(double y) { return Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * y)))); }
    /** 640 m en coordenadas mundo (0..1) a esa latitud. */
    static double ladoMundo(double lat) { return LADO_M / (40075016.686 * Math.cos(Math.toRadians(lat))); }

    // ------------------------------------------------------------------ ayudantes

    private TextView texto(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private Button botonChico(String s, int fondo, int letra) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(letra);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setMinWidth(0); b.setMinimumWidth(0); b.setMinHeight(0); b.setMinimumHeight(0);
        b.setBackground(redondeado(fondo, 8));
        b.setStateListAnimator(null);
        return b;
    }

    private Button botonGrande(String s, boolean primario) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(primario ? Color.WHITE : VERDE);
        GradientDrawable g = redondeado(primario ? VERDE : Color.WHITE, 10);
        if (!primario) g.setStroke(dp(1), Color.parseColor("#E1E4DE"));
        b.setBackground(g);
        b.setStateListAnimator(null);
        return b;
    }

    private GradientDrawable redondeado(int color, int radioDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radioDp));
        return g;
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
