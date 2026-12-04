package mx.tecnm.eurosat;

import android.content.Context;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Historial de diagnósticos guardado en el teléfono (archivo historial.json) y envío al nodo de niebla.
 *
 * Cada diagnóstico se guarda primero en el teléfono, con o sin internet. Cuando hay red se mandan los
 * pendientes a POST {servidor}/resultados. Cada uno lleva un id único: si el envío se corta y se repite,
 * el servidor no lo duplica (envío diferido).
 */
public class Historial {

    public static class Registro {
        public String id, fecha, parcela, clase, claseEs, modelo, origen;
        public float probabilidad;
        public boolean concluyente, enviado;
        public double ms;
        public Double lat, lon;

        JSONObject aJson(boolean paraServidor) throws Exception {
            JSONObject j = new JSONObject();
            j.put("id", id).put("fecha", fecha).put("parcela", parcela).put("clase", clase).put("clase_es", claseEs)
                    .put("probabilidad", (double) probabilidad).put("concluyente", concluyente).put("modelo", modelo)
                    .put("ms", ms).put("origen", origen);
            if (lat != null) j.put("lat", lat).put("lon", lon);
            if (paraServidor) j.put("dispositivo", dispositivo());
            else j.put("enviado", enviado);
            return j;
        }

        static Registro deJson(JSONObject j) {
            Registro r = new Registro();
            r.id = j.optString("id");
            r.fecha = j.optString("fecha");
            r.parcela = j.isNull("parcela") ? null : j.optString("parcela");
            r.clase = j.optString("clase");
            r.claseEs = j.optString("clase_es");
            r.probabilidad = (float) j.optDouble("probabilidad");
            r.concluyente = j.optBoolean("concluyente");
            r.modelo = j.optString("modelo");
            r.ms = j.optDouble("ms");
            r.origen = j.isNull("origen") ? null : j.optString("origen");
            if (j.has("lat")) { r.lat = j.optDouble("lat"); r.lon = j.optDouble("lon"); }
            r.enviado = j.optBoolean("enviado");
            return r;
        }
    }

    /** Resultado de un envío al servidor. */
    public static class Envio {
        public boolean ok;
        public int enviados, guardados, repetidos;
        public long ms;
        public String error;
    }

    private final File archivo;
    private final List<Registro> registros = new ArrayList<>();

    public Historial(Context c) {
        archivo = new File(c.getFilesDir(), "historial.json");
        try {
            JSONArray a = new JSONArray(new String(leer(new FileInputStream(archivo)), "UTF-8"));
            for (int i = 0; i < a.length(); i++) registros.add(Registro.deJson(a.getJSONObject(i)));
        } catch (Exception sinArchivoTodavia) { }
    }

    public static String dispositivo() {
        return Build.MANUFACTURER + " " + Build.MODEL;
    }

    public static String ahoraIso() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US);
        return f.format(new Date());
    }

    public synchronized Registro agregar(Clasificador.Config cfg, Clasificador.Resultado r, float umbral,
                                         String parcela, String origen, Double lat, Double lon) {
        Registro g = new Registro();
        g.id = UUID.randomUUID().toString();
        g.fecha = ahoraIso();
        g.parcela = parcela == null || parcela.trim().isEmpty() ? null : parcela.trim();
        g.clase = cfg.clases[r.mejor];
        g.claseEs = cfg.clasesEs[r.mejor];
        g.probabilidad = r.confianza;
        g.concluyente = r.confianza >= umbral;
        g.modelo = r.modelo;
        g.ms = Math.round(r.ms * 100) / 100.0;
        g.origen = origen;
        g.lat = lat;
        g.lon = lon;
        registros.add(0, g);
        guardar();
        return g;
    }

    public synchronized List<Registro> todos() { return new ArrayList<>(registros); }

    public synchronized int pendientes() {
        int n = 0;
        for (Registro r : registros) if (!r.enviado) n++;
        return n;
    }

    public synchronized void borrarTodo() {
        registros.clear();
        guardar();
    }

    /** Manda los pendientes a POST {servidor}/resultados. Se llama desde un hilo de fondo. */
    public Envio enviarPendientes(String servidor) {
        Envio e = new Envio();
        List<Registro> lista = new ArrayList<>();
        JSONArray cuerpo = new JSONArray();
        synchronized (this) {
            try {
                for (Registro r : registros) if (!r.enviado) { lista.add(r); cuerpo.put(r.aJson(true)); }
            } catch (Exception ex) { e.error = ex.getMessage(); return e; }
        }
        if (lista.isEmpty()) { e.ok = true; return e; }
        long t0 = System.nanoTime();
        try {
            String resp = pedir(servidor + "/resultados", "POST", "application/json",
                    cuerpo.toString().getBytes("UTF-8"), 90000);
            JSONObject j = new JSONObject(resp);
            e.guardados = j.optInt("guardados");
            e.repetidos = j.optInt("repetidos");
            synchronized (this) {
                for (Registro r : lista) r.enviado = true;
                guardar();
            }
            e.ok = true;
            e.enviados = lista.size();
        } catch (Exception ex) {
            e.error = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
        }
        e.ms = (System.nanoTime() - t0) / 1000000;
        return e;
    }

    private void guardar() {
        try {
            JSONArray a = new JSONArray();
            for (Registro r : registros) a.put(r.aJson(false));
            File tmp = new File(archivo.getPath() + ".tmp");
            OutputStream o = new FileOutputStream(tmp);
            o.write(a.toString().getBytes("UTF-8"));
            o.close();
            tmp.renameTo(archivo);
        } catch (Exception ignorada) { }
    }

    // ------------------------------------------------------------------ HTTP (sin librerías)

    /** Petición HTTP sencilla; devuelve el cuerpo o lanza una excepción con el código de error. */
    static String pedir(String url, String metodo, String tipo, byte[] cuerpo, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(Math.min(timeoutMs, 15000));
        c.setReadTimeout(timeoutMs);
        c.setRequestMethod(metodo);
        c.setRequestProperty("Accept", "application/json");
        if (cuerpo != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", tipo);
            c.setFixedLengthStreamingMode(cuerpo.length);
            OutputStream o = c.getOutputStream();
            o.write(cuerpo);
            o.close();
        }
        int codigo = c.getResponseCode();
        InputStream in = codigo < 400 ? c.getInputStream() : c.getErrorStream();
        String texto = in != null ? new String(leer(in), "UTF-8") : "";
        c.disconnect();
        if (codigo >= 400) throw new Exception("el servidor respondió " + codigo + " " + texto);
        return texto;
    }

    /** Arma un cuerpo multipart/form-data con un archivo PNG y campos de texto (para POST /predecir). */
    static byte[] multipart(String limite, byte[] png, String... campos) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int i = 0; i + 1 < campos.length; i += 2)
            b.write(("--" + limite + "\r\nContent-Disposition: form-data; name=\"" + campos[i] + "\"\r\n\r\n"
                    + campos[i + 1] + "\r\n").getBytes("UTF-8"));
        b.write(("--" + limite + "\r\nContent-Disposition: form-data; name=\"archivo\"; filename=\"imagen.png\"\r\n"
                + "Content-Type: image/png\r\n\r\n").getBytes("UTF-8"));
        b.write(png);
        b.write(("\r\n--" + limite + "--\r\n").getBytes("UTF-8"));
        return b.toByteArray();
    }

    static byte[] leer(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        in.close();
        return o.toByteArray();
    }
}
