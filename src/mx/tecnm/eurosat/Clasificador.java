package mx.tecnm.eurosat;

import android.content.Context;
import android.graphics.Bitmap;

import org.json.JSONArray;
import org.json.JSONObject;
import org.tensorflow.lite.Interpreter;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Carga un modelo .tflite de assets/ y clasifica imágenes.
 *
 * Preprocesamiento (igual que en el notebook y en la app web):
 *   recorte cuadrado central → 64 × 64 bilineal → píxeles R, G, B de 0 a 255 en float.
 *   La división entre 255 la hace la capa Rescaling que va dentro del modelo.
 */
public class Clasificador {

    /** El modelo principal cargado por MainActivity; lo usa también el mapa ("Cobertura alrededor"). */
    static Clasificador compartido;

    /** Configuración leída de assets/config.json (la genera la sección 4 del notebook). */
    public static class Config {
        public String modeloPrincipal, nombre;
        public List<String> modelos = new ArrayList<>();
        public String[] clases, clasesEs;
        public int tam;
        public float media, desviacion, umbral;

        static Config leer(Context c) throws Exception {
            JSONObject j = new JSONObject(new String(leerAsset(c, "config.json"), "UTF-8"));
            Config cfg = new Config();
            cfg.modeloPrincipal = j.getString("modelo");
            cfg.nombre = j.optString("nombre", "CNN EuroSAT");
            cfg.modelos.add(cfg.modeloPrincipal);
            JSONArray comp = j.optJSONArray("modelos_comparar");
            if (comp != null)
                for (int i = 0; i < comp.length(); i++)
                    if (!cfg.modelos.contains(comp.getString(i))) cfg.modelos.add(comp.getString(i));
            JSONArray cl = j.getJSONArray("clases");
            JSONArray es = j.optJSONArray("clases_es");
            cfg.clases = new String[cl.length()];
            cfg.clasesEs = new String[cl.length()];
            for (int i = 0; i < cl.length(); i++) {
                cfg.clases[i] = cl.getString(i);
                cfg.clasesEs[i] = es != null ? es.getString(i) : cfg.clases[i];
            }
            cfg.tam = j.optInt("tam_imagen", 64);
            cfg.media = (float) j.optDouble("media", 0.0);
            cfg.desviacion = (float) j.optDouble("desviacion", 1.0);
            cfg.umbral = (float) j.optDouble("umbral", 0.7);
            return cfg;
        }
    }

    /** Resultado de una predicción. */
    public static class Resultado {
        public float[] probabilidades;
        public int mejor;
        public float confianza;
        public double ms;
        public String modelo;
    }

    public final Config cfg;
    public final String archivo;
    public final long bytes;
    private final Interpreter interprete;
    private final int nClases;
    /** Mediciones de rendimiento (Fase 6): carga del modelo, primera inferencia y promedio de las siguientes. */
    public double msCarga, msPrimera = -1, msSiguientesTotal;
    public int nSiguientes;

    public Clasificador(Context c, Config cfg, String archivo) throws Exception {
        this.cfg = cfg;
        this.archivo = archivo;
        long t0 = System.nanoTime();
        byte[] datos = leerAsset(c, archivo);
        this.bytes = datos.length;
        ByteBuffer buf = ByteBuffer.allocateDirect(datos.length).order(ByteOrder.nativeOrder());
        buf.put(datos).rewind();
        Interpreter.Options op = new Interpreter.Options();
        op.setNumThreads(2);
        interprete = new Interpreter(buf, op);
        int[] forma = interprete.getInputTensor(0).shape();
        if (forma.length != 4 || forma[1] != cfg.tam || forma[2] != cfg.tam || forma[3] != 3)
            throw new IllegalStateException(archivo + " espera una entrada " + java.util.Arrays.toString(forma)
                    + "; esta app necesita [1, " + cfg.tam + ", " + cfg.tam + ", 3] (modelo RGB)");
        nClases = interprete.getOutputTensor(0).shape()[1];
        if (nClases != cfg.clases.length)
            throw new IllegalStateException(archivo + " tiene " + nClases + " salidas y config.json "
                    + cfg.clases.length + " clases");
        msCarga = (System.nanoTime() - t0) / 1e6;
    }

    public double msSiguientesPromedio() { return nSiguientes == 0 ? -1 : msSiguientesTotal / nSiguientes; }

    /** Recorte cuadrado central (para no deformar la imagen). */
    public static Bitmap cuadrado(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight(), l = Math.min(w, h);
        if (w == h) return b;
        return Bitmap.createBitmap(b, (w - l) / 2, (h - l) / 2, l, l);
    }

    /** La imagen de tam × tam que ve la red. */
    public Bitmap entradaRed(Bitmap original) {
        return Bitmap.createScaledBitmap(cuadrado(original), cfg.tam, cfg.tam, true);
    }

    public synchronized Resultado clasificar(Bitmap original) {
        Bitmap peque = entradaRed(original);
        int t = cfg.tam;
        int[] pix = new int[t * t];
        peque.getPixels(pix, 0, t, 0, 0, t, t);
        float[][][][] x = new float[1][t][t][3];
        for (int i = 0; i < t; i++)
            for (int j = 0; j < t; j++) {
                int p = pix[i * t + j];
                x[0][i][j][0] = (((p >> 16) & 0xFF) - cfg.media) / cfg.desviacion;
                x[0][i][j][1] = (((p >> 8) & 0xFF) - cfg.media) / cfg.desviacion;
                x[0][i][j][2] = ((p & 0xFF) - cfg.media) / cfg.desviacion;
            }
        float[][] y = new float[1][nClases];
        long t0 = System.nanoTime();
        interprete.run(x, y);
        Resultado r = new Resultado();
        r.ms = (System.nanoTime() - t0) / 1e6;
        if (msPrimera < 0) msPrimera = r.ms;
        else { msSiguientesTotal += r.ms; nSiguientes++; }
        r.modelo = archivo;
        r.probabilidades = softmaxSiHaceFalta(y[0]);
        for (int k = 1; k < nClases; k++) if (r.probabilidades[k] > r.probabilidades[r.mejor]) r.mejor = k;
        r.confianza = r.probabilidades[r.mejor];
        return r;
    }

    /** Si el modelo diera logits (sin softmax, como el de PyTorch), los convierte a probabilidades. */
    private static float[] softmaxSiHaceFalta(float[] v) {
        float suma = 0, max = -Float.MAX_VALUE;
        boolean negativos = false;
        for (float f : v) { suma += f; max = Math.max(max, f); if (f < 0) negativos = true; }
        if (!negativos && Math.abs(suma - 1) < 0.01f) return v;
        float[] p = new float[v.length];
        float s = 0;
        for (int i = 0; i < v.length; i++) { p[i] = (float) Math.exp(v[i] - max); s += p[i]; }
        for (int i = 0; i < v.length; i++) p[i] /= s;
        return p;
    }

    public void cerrar() { interprete.close(); }

    static byte[] leerAsset(Context c, String nombre) throws Exception {
        InputStream in = c.getAssets().open(nombre);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        int n;
        while ((n = in.read(b)) > 0) out.write(b, 0, n);
        in.close();
        return out.toByteArray();
    }
}
