package com.artesanodigital.estudio;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.webkit.WebViewAssetLoader;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

// Envoltorio de Artesano Estudio.
// Base 3.75: la app se sirve por WebViewAssetLoader con origen
// https://appassets.androidplatform.net (con file:/// el WebView bloquea
// los fetch() locales y los productos 3D no cargaban).
// Puentes: selector de archivos y guardado de descargas (blob:/data:)
// en Descargas via ArtesanoBridge.save().
//
// ACTUALIZACION AUTOMATICA (diseno aprobado por Wicho el 2026-12-14;
// encargado de nuevo el 2026-12-19 para no recompilar con OpenCode a
// cada cambio de la app):
//  - La app completa va dentro de la APK (assets/www) y funciona sin
//    internet: ese es el respaldo permanente.
//  - Al abrir, y cuando la app lo pide con ArtesanoBridge.checkUpdate()
//    (su boton «Buscar actualizacion»), se lee un manifiesto chico:
//        MANIFEST_URL -> {"version":"3.225","url":".../app-3.225.zip",
//                         "sha256":"..."}
//  - Si la version del manifiesto es mayor que la que se esta sirviendo,
//    el zip se baja EN SEGUNDO PLANO, se verifica su SHA-256, se
//    descomprime en almacenamiento interno y se estrena AL SIGUIENTE
//    ARRANQUE. El origen servido no cambia (appassets.androidplatform.net),
//    asi que localStorage (proyectos e historial) sobrevive al cambio.
//  - Cualquier fallo (sin red, hash distinto, zip roto, falta index.html)
//    descarta la descarga y la app sigue con la copia anterior o con la
//    de la APK. Nunca se borra el respaldo de assets.
//  - Solo los cambios de este cascaron nativo piden un APK nuevo encima.
public class MainActivity extends Activity {
    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    private static final int FILE_CHOOSER = 1001;

    // Direccion fija del manifiesto de versiones. La mantiene Muse en
    // cada publicacion de la app (ver AUTOUPDATE-ESPEC.md).
    private static final String MANIFEST_URL =
            "https://wichonemes.github.io/Artesano-estudio/version.json";
    // Version de la app que va DENTRO de esta APK. Se actualiza al armar
    // cada paquete (queda en la lista del PROMPT de OpenCode).
    private static final String BUNDLED_APP_VERSION = "2.30";

    private volatile boolean checking = false;

    // Intercepta los clics de descarga que genera la app (a[download] con
    // blob: o data:) y manda el contenido al puente nativo. Sin esto, en
    // WebView esos clics no guardan nada.
    private static final String DOWNLOAD_HOOK =
        "(function(){if(window.__artesanoDl)return;window.__artesanoDl=1;" +
        "document.addEventListener('click',function(e){" +
        "var a=e.target.closest?e.target.closest('a[download]'):null;" +
        "if(!a||!a.href)return;" +
        "if(a.href.indexOf('blob:')!==0&&a.href.indexOf('data:')!==0)return;" +
        "e.preventDefault();e.stopPropagation();" +
        "var name=a.getAttribute('download')||'artesano';" +
        "fetch(a.href).then(function(r){return r.blob();}).then(function(b){" +
        "var fr=new FileReader();" +
        "fr.onload=function(){ArtesanoBridge.save(name,b.type||'application/octet-stream',fr.result);};" +
        "fr.readAsDataURL(b);});" +
        "},true);})();";

    public class Bridge {
        @JavascriptInterface
        public void save(String name, String mime, String dataUrl) {
            try {
                String safe = (name == null || name.isEmpty() ? "artesano" : name)
                        .replaceAll("[\\\\/:*?\"<>|]", "_");
                String b64 = dataUrl.substring(dataUrl.indexOf(',') + 1);
                byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.Downloads.DISPLAY_NAME, safe);
                    if (mime != null && !mime.isEmpty()) v.put(MediaStore.Downloads.MIME_TYPE, mime);
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (uri == null) throw new Exception("sin destino");
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                        out.write(bytes);
                    }
                } else {
                    File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                    try (FileOutputStream out = new FileOutputStream(new File(dir, safe))) {
                        out.write(bytes);
                    }
                }
                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        "Guardado en Descargas: " + safe, Toast.LENGTH_LONG).show());
            } catch (Exception ex) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        "No se pudo guardar el archivo", Toast.LENGTH_LONG).show());
            }
        }

        // La app lo llama desde su boton «Buscar actualizacion» cuando
        // corre dentro de la APK. En la web no existe el puente y la app
        // usa su propio aviso.
        @JavascriptInterface
        public void checkUpdate() {
            startUpdateCheck(true);
        }
    }

    // ---------- Actualizacion automatica ----------

    private File updateRoot() { return new File(getFilesDir(), "update"); }
    private File updateWww()  { return new File(updateRoot(), "www"); }

    private static int[] parseVer(String v) {
        try {
            String[] p = v.trim().split("\\.");
            int[] out = new int[p.length];
            for (int i = 0; i < p.length; i++) out[i] = Integer.parseInt(p[i]);
            return out;
        } catch (Exception e) { return new int[]{0}; }
    }

    private static int cmpVer(String a, String b) {
        int[] x = parseVer(a), y = parseVer(b);
        int n = Math.max(x.length, y.length);
        for (int i = 0; i < n; i++) {
            int xi = i < x.length ? x[i] : 0, yi = i < y.length ? y[i] : 0;
            if (xi != yi) return xi < yi ? -1 : 1;
        }
        return 0;
    }

    private String updatedVersion() {
        try {
            File f = new File(updateRoot(), "version.txt");
            if (!new File(updateWww(), "index.html").exists() || !f.exists()) return null;
            byte[] buf = new byte[(int) f.length()];
            try (FileInputStream in = new FileInputStream(f)) {
                int read = in.read(buf);
                if (read <= 0) return null;
            }
            String v = new String(buf, "UTF-8").trim();
            return v.isEmpty() ? null : v;
        } catch (Exception e) { return null; }
    }

    private String currentVersion() {
        String u = updatedVersion();
        return (u != null && cmpVer(u, BUNDLED_APP_VERSION) > 0) ? u : BUNDLED_APP_VERSION;
    }

    private void notifyApp(String status, String version) {
        final String js = "window.__artesanoUpdate&&window.__artesanoUpdate('"
                + status + "','" + version + "');";
        runOnUiThread(() -> { if (web != null) web.evaluateJavascript(js, null); });
    }

    private void startUpdateCheck(final boolean manual) {
        if (checking) { if (manual) notifyApp("ocupado", currentVersion()); return; }
        checking = true;
        new Thread(() -> {
            File staging = new File(updateRoot(), "staging");
            try {
                JSONObject m = new JSONObject(readUrl(MANIFEST_URL));
                String newVer = m.getString("version");
                String zipUrl = m.getString("url");
                String sha = m.optString("sha256", "");
                if (cmpVer(newVer, currentVersion()) <= 0) {
                    if (manual) notifyApp("aldia", currentVersion());
                    return;
                }
                deleteRec(staging);
                staging.mkdirs();
                File zip = new File(staging, "app.zip");
                download(zipUrl, zip);
                if (!sha.isEmpty() && !sha256(zip).equalsIgnoreCase(sha))
                    throw new Exception("hash distinto");
                File wwwStage = new File(staging, "www");
                unzip(zip, wwwStage);
                if (!new File(wwwStage, "index.html").exists())
                    throw new Exception("sin index.html");
                // Intercambio: la copia nueva queda lista y se estrena al
                // siguiente arranque (diseno aprobado).
                deleteRec(updateWww());
                if (!wwwStage.renameTo(updateWww()))
                    throw new Exception("no se pudo instalar");
                writeText(new File(updateRoot(), "version.txt"), newVer);
                notifyApp("descargada", newVer);
                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        "Nueva version " + newVer + " descargada: se estrena al abrir de nuevo",
                        Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                if (manual) notifyApp("error", currentVersion());
            } finally {
                deleteRec(staging);
                checking = false;
            }
        }).start();
    }

    private static String readUrl(String u) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        try (InputStream in = new BufferedInputStream(c.getInputStream())) {
            StringBuilder sb = new StringBuilder();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, "UTF-8"));
            return sb.toString();
        } finally { c.disconnect(); }
    }

    private static void download(String u, File dest) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        try (InputStream in = new BufferedInputStream(c.getInputStream());
             OutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally { c.disconnect(); }
    }

    private static String sha256(File f) throws Exception {
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) d.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : d.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static void unzip(File zip, File destDir) throws Exception {
        String base = destDir.getCanonicalPath();
        try (ZipInputStream zin = new ZipInputStream(
                new BufferedInputStream(new FileInputStream(zip)))) {
            ZipEntry e;
            byte[] buf = new byte[65536];
            while ((e = zin.getNextEntry()) != null) {
                File out = new File(destDir, e.getName());
                if (!out.getCanonicalPath().startsWith(base))
                    throw new Exception("ruta fuera de destino");
                if (e.isDirectory()) { out.mkdirs(); continue; }
                if (out.getParentFile() != null) out.getParentFile().mkdirs();
                try (OutputStream os = new FileOutputStream(out)) {
                    int n;
                    while ((n = zin.read(buf)) > 0) os.write(buf, 0, n);
                }
            }
        }
    }

    private static void writeText(File f, String text) throws Exception {
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes("UTF-8"));
        }
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRec(k);
        }
        f.delete();
    }

    // ---------- Actividad ----------

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);          // proyectos / historial (localStorage)
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.addJavascriptInterface(new Bridge(), "ArtesanoBridge");
        // Si hay una copia actualizada sana en almacenamiento interno se
        // sirve esa; si no, la de la APK. Mismo origen en ambos casos.
        WebViewAssetLoader.Builder b = new WebViewAssetLoader.Builder();
        String upd = updatedVersion();
        if (upd != null && cmpVer(upd, BUNDLED_APP_VERSION) > 0) {
            // La copia descargada trae index.html en su raiz (sin la
            // carpeta www/ de los assets de la APK): el prefijo servido
            // es /assets/www/ contra esa raiz, para que las rutas cuadren.
            b.addPathHandler("/assets/www/", new WebViewAssetLoader.InternalStoragePathHandler(this, updateWww()));
        } else {
            b.addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this));
        }
        final WebViewAssetLoader assetLoader = b.build();
        web.setWebViewClient(new WebViewClient() {
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(
                    WebView view, android.webkit.WebResourceRequest request) {
                return assetLoader.shouldInterceptRequest(request.getUrl());
            }
            @Override public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript(DOWNLOAD_HOOK, null);
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb,
                    FileChooserParams params) {
                fileCallback = cb;
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                startActivityForResult(Intent.createChooser(i, "Elegir archivo"), FILE_CHOOSER);
                return true;
            }
        });
        web.loadUrl("https://appassets.androidplatform.net/assets/www/index.html");
        // Revisa en segundo plano si hay version nueva (diseno aprobado).
        startUpdateCheck(false);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == FILE_CHOOSER && fileCallback != null) {
            Uri[] out = null;
            if (res == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    out = new Uri[n];
                    for (int i = 0; i < n; i++) out[i] = data.getClipData().getItemAt(i).getUri();
                } else if (data.getData() != null) out = new Uri[]{ data.getData() };
            }
            fileCallback.onReceiveValue(out);
            fileCallback = null;
        }
    }


    // Al salir de la app (otra ventana/llamada), la musica se calla:
    // se pausan los elementos de audio/video y cualquier AudioContext global.
    @Override protected void onPause() {
        super.onPause();
        if (web != null) {
            web.evaluateJavascript(
                "window.__artesanoBg={ctx:[],file:false};" +
                "document.querySelectorAll('audio,video').forEach(function(m){try{m.pause()}catch(e){}});" +
                "[window.music,window.sfx].forEach(function(o){try{if(o&&o.ctx&&o.ctx.state==='running'){window.__artesanoBg.ctx.push(o.ctx);o.ctx.suspend();}}catch(e){}});" +
                "try{if(window.music&&music.fileEl&&!music.fileEl.paused){window.__artesanoBg.file=true;music.fileEl.pause();}}catch(e){}",
                null);
            web.onPause();
            web.pauseTimers();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (web != null) {
            web.onResume();
            web.resumeTimers();
            web.evaluateJavascript(
                "try{var b=window.__artesanoBg;if(b){b.ctx.forEach(function(c){try{c.resume()}catch(e){}});" +
                "if(b.file&&window.music&&music.on&&music.fileEl){var p=music.fileEl.play();if(p&&p.catch)p.catch(function(){});}" +
                "window.__artesanoBg=null;}}catch(e){}",
                null);
        }
    }

    @Override public void onBackPressed() {
        if (web.canGoBack()) web.goBack(); else super.onBackPressed();
    }
}
