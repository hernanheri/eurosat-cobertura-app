package mx.pi.cobertura;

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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lee assets/config.json y los modelos .tflite que genera la sección 4 del notebook,
 * y clasifica imágenes RGB igual que en el entrenamiento: recorte cuadrado central,
 * 64 × 64 píxeles, valores 0–255 (la capa Rescaling del modelo divide entre 255).
 */
public class Clasificador implements AutoCloseable {

    /** Resultado de una predicción. */
    public static class Resultado {
        public final float[] probabilidades;
        public final int clase;
        public final float confianza;
        public final double ms;
        public final String modelo;

        Resultado(float[] p, double ms, String modelo) {
            this.probabilidades = p;
            int k = 0;
            for (int i = 1; i < p.length; i++) if (p[i] > p[k]) k = i;
            this.clase = k;
            this.confianza = p[k];
            this.ms = ms;
            this.modelo = modelo;
        }
    }

    public final String nombre;
    public final String[] clases;
    public final String[] clasesEs;
    public final int tam;
    public final float umbralConfig;
    public final String modeloPrincipal;
    private final float media;
    private final float desviacion;
    private final Map<String, Interpreter> modelos = new LinkedHashMap<>();
    private final Map<String, Integer> tamKb = new LinkedHashMap<>();

    public Clasificador(Context ctx) throws Exception {
        JSONObject cfg = new JSONObject(new String(leer(ctx, "config.json"), "UTF-8"));
        nombre = cfg.optString("nombre", "CNN EuroSAT");
        JSONArray c = cfg.getJSONArray("clases");
        JSONArray ce = cfg.optJSONArray("clases_es");
        clases = new String[c.length()];
        clasesEs = new String[c.length()];
        for (int i = 0; i < c.length(); i++) {
            clases[i] = c.getString(i);
            clasesEs[i] = ce != null ? ce.getString(i) : clases[i];
        }
        tam = cfg.optInt("tam_imagen", 64);
        umbralConfig = (float) cfg.optDouble("umbral", 0.7);
        media = (float) cfg.optDouble("media", 0.0);
        desviacion = (float) cfg.optDouble("desviacion", 1.0);
        modeloPrincipal = cfg.getString("modelo");

        List<String> nombres = new ArrayList<>();
        nombres.add(modeloPrincipal);
        JSONArray comp = cfg.optJSONArray("modelos_comparar");
        if (comp != null)
            for (int i = 0; i < comp.length(); i++)
                if (!nombres.contains(comp.getString(i))) nombres.add(comp.getString(i));

        for (String n : nombres) {
            byte[] datos;
            try {
                datos = leer(ctx, n);
            } catch (Exception e) {
                if (n.equals(modeloPrincipal)) throw new Exception("Falta assets/" + n);
                continue;                                   // el cuantizado es opcional
            }
            ByteBuffer buf = ByteBuffer.allocateDirect(datos.length).order(ByteOrder.nativeOrder());
            buf.put(datos).rewind();
            Interpreter.Options op = new Interpreter.Options().setNumThreads(2);
            Interpreter it = new Interpreter(buf, op);
            int[] forma = it.getInputTensor(0).shape();
            if (forma.length != 4 || forma[1] != tam || forma[2] != tam || forma[3] != 3)
                throw new Exception(n + " espera una entrada " + java.util.Arrays.toString(forma)
                        + " y la app envía [1, " + tam + ", " + tam + ", 3]");
            modelos.put(n, it);
            tamKb.put(n, Math.round(datos.length / 1024f));
        }
    }

    public List<String> nombresModelos() {
        return new ArrayList<>(modelos.keySet());
    }

    public int kb(String modelo) {
        Integer v = tamKb.get(modelo);
        return v == null ? 0 : v;
    }

    /** Recorta el cuadrado central y lo reduce a tam × tam (lo que "ve" la red). */
    public Bitmap preparar(Bitmap original) {
        int w = original.getWidth(), h = original.getHeight(), l = Math.min(w, h);
        Bitmap cuadrado = Bitmap.createBitmap(original, (w - l) / 2, (h - l) / 2, l, l);
        return Bitmap.createScaledBitmap(cuadrado, tam, tam, true);
    }

    public synchronized Resultado clasificar(Bitmap pequena, String modelo) {
        Interpreter it = modelos.get(modelo == null ? modeloPrincipal : modelo);
        if (it == null) it = modelos.get(modeloPrincipal);
        int[] px = new int[tam * tam];
        pequena.getPixels(px, 0, tam, 0, 0, tam, tam);
        float[][][][] x = new float[1][tam][tam][3];
        for (int i = 0; i < px.length; i++) {
            int v = px[i];
            float[] p = x[0][i / tam][i % tam];
            p[0] = (((v >> 16) & 0xFF) - media) / desviacion;
            p[1] = (((v >> 8) & 0xFF) - media) / desviacion;
            p[2] = ((v & 0xFF) - media) / desviacion;
        }
        float[][] y = new float[1][clases.length];
        long t0 = System.nanoTime();
        it.run(x, y);
        double ms = (System.nanoTime() - t0) / 1e6;
        return new Resultado(normalizar(y[0]), ms, modelo == null ? modeloPrincipal : modelo);
    }

    /** Si el modelo diera logits (sin softmax), los convierte en probabilidades. */
    private static float[] normalizar(float[] y) {
        float suma = 0, max = y[0];
        boolean negativo = false;
        for (float v : y) {
            suma += v;
            if (v < 0) negativo = true;
            if (v > max) max = v;
        }
        if (!negativo && Math.abs(suma - 1f) < 0.01f) return y;
        float[] p = new float[y.length];
        float s = 0;
        for (int i = 0; i < y.length; i++) { p[i] = (float) Math.exp(y[i] - max); s += p[i]; }
        for (int i = 0; i < y.length; i++) p[i] /= s;
        return p;
    }

    static byte[] leer(Context ctx, String asset) throws Exception {
        try (InputStream in = ctx.getAssets().open(asset)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            return out.toByteArray();
        }
    }

    @Override
    public void close() {
        for (Interpreter it : modelos.values()) it.close();
        modelos.clear();
    }
}
