package it.vocetesto.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final String APP_URL = "https://paololombardox-hue.github.io/Voce-testo/";
    private static final int PICK_FILE = 101;
    private static final long MAX_BYTES = 80L * 1024 * 1024;

    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    private TextToSpeech tts;
    private volatile boolean ttsReady = false;
    private volatile String pendingShared = "";
    private final Handler ui = new Handler(Looper.getMainLooper());

    // Creazione file audio
    private final List<File> parts = new ArrayList<>();
    private List<String> fileChunks = new ArrayList<>();
    private int fileIdx = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.parseColor("#0b3d35"));

        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setAllowFileAccess(false);

        web.addJavascriptInterface(new Bridge(), "AndroidVT");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (u.toString().startsWith(APP_URL)) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) {}
                return true;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame()) {
                    String html = "<html><head><meta name='viewport' content='width=device-width,initial-scale=1'></head>"
                            + "<body style='font-family:sans-serif;background:#0b3d35;color:#fff;padding:32px;text-align:center'>"
                            + "<h2>VoceTesto</h2><p>Serve la connessione a internet per il primo avvio.</p>"
                            + "<p><a style='color:#25d366;font-size:20px' href='" + APP_URL + "'>Riprova</a></p></body></html>";
                    view.loadDataWithBaseURL(APP_URL, html, "text/html", "utf-8", null);
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                notifyShared();
                if (ttsReady) js("window.vtVoicesReady&&window.vtVoicesReady()");
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "video/*", "application/ogg"});
                try {
                    startActivityForResult(Intent.createChooser(i, "Scegli un vocale"), PICK_FILE);
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }
        });

        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                tts.setLanguage(Locale.ITALY);
                ttsReady = true;
                tts.setOnUtteranceProgressListener(new Progress());
                js("window.vtVoicesReady&&window.vtVoicesReady()");
            }
        });

        handleIntent(getIntent());
        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl(APP_URL);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
        notifyShared();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PICK_FILE && fileCallback != null) {
            Uri[] result = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                result = new Uri[]{data.getData()};
            }
            fileCallback.onReceiveValue(result);
            fileCallback = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (tts != null) { tts.stop(); tts.shutdown(); }
        web.destroy();
        super.onDestroy();
    }

    // ---------- Contenuti ricevuti da altre app ----------

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        try {
            Uri uri = null;
            if (Intent.ACTION_SEND.equals(action)) {
                uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
                if (uri == null) {
                    CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
                    if (text != null && text.length() > 0) {
                        JSONObject o = new JSONObject();
                        o.put("text", text.toString());
                        pendingShared = o.toString();
                        return;
                    }
                }
            } else if (Intent.ACTION_VIEW.equals(action)) {
                uri = intent.getData();
            }
            if (uri == null) return;

            String name = "vocale.opus";
            try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0 && c.getString(idx) != null) name = c.getString(idx);
                }
            } catch (Exception ignored) {}
            String mime = intent.getType();
            if (mime == null) mime = getContentResolver().getType(uri);
            if (mime == null) mime = "audio/ogg";

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                byte[] buf = new byte[65536];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_BYTES) throw new Exception("File troppo grande");
                    bos.write(buf, 0, n);
                }
            }
            JSONObject o = new JSONObject();
            o.put("name", name);
            o.put("mime", mime);
            o.put("b64", Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP));
            pendingShared = o.toString();
        } catch (Exception e) {
            Toast.makeText(this, "Non riesco ad aprire il file: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void notifyShared() {
        if (!pendingShared.isEmpty()) js("window.vtNativeShared&&window.vtNativeShared()");
    }

    private void js(String code) {
        ui.post(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }

    private static String q(String s) {
        return JSONObject.quote(s == null ? "" : s);
    }

    // ---------- Sintesi vocale ----------

    private void applyVoice(String voiceName, float rate) {
        tts.setSpeechRate(rate);
        if (voiceName != null && !voiceName.isEmpty()) {
            try {
                for (Voice v : tts.getVoices()) {
                    if (v.getName().equals(voiceName)) { tts.setVoice(v); return; }
                }
            } catch (Exception ignored) {}
        }
        tts.setLanguage(Locale.ITALY);
    }

    private class Progress extends UtteranceProgressListener {
        @Override public void onStart(String id) {}

        @Override public void onDone(String id) {
            if (id.startsWith("s:")) js("window.vtTtsDone&&window.vtTtsDone(" + q(id.substring(2)) + ")");
            else if (id.startsWith("f:")) ui.post(MainActivity.this::nextFilePart);
        }

        @Override public void onError(String id) {
            if (id.startsWith("s:")) js("window.vtTtsError&&window.vtTtsError(" + q(id.substring(2)) + ")");
            else if (id.startsWith("f:")) js("window.vtAudioError&&window.vtAudioError('Errore nella sintesi')");
        }
    }

    private void nextFilePart() {
        if (fileIdx >= fileChunks.size()) { finishFile(); return; }
        File dir = new File(getCacheDir(), "tts");
        File part = new File(dir, "part" + fileIdx + ".wav");
        parts.add(part);
        int pct = Math.round(fileIdx * 100f / fileChunks.size());
        js("window.vtAudioProgress&&window.vtAudioProgress(" + pct + ")");
        Bundle params = new Bundle();
        int r = tts.synthesizeToFile(fileChunks.get(fileIdx), params, part, "f:" + fileIdx);
        fileIdx++;
        if (r != TextToSpeech.SUCCESS) js("window.vtAudioError&&window.vtAudioError('Sintesi non riuscita')");
    }

    private void finishFile() {
        new Thread(() -> {
            try {
                File out = new File(new File(getCacheDir(), "tts"), "VoceTesto.wav");
                joinWav(parts, out);
                for (File p : parts) p.delete();
                parts.clear();
                Uri uri = FileProvider.getUriForFile(this, "it.vocetesto.app.files", out);
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("audio/wav");
                send.putExtra(Intent.EXTRA_STREAM, uri);
                send.setClipData(ClipData.newRawUri("VoceTesto.wav", uri));
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                ui.post(() -> {
                    js("window.vtAudioReady&&window.vtAudioReady()");
                    startActivity(Intent.createChooser(send, "Invia o salva l'audio"));
                });
            } catch (Exception e) {
                js("window.vtAudioError&&window.vtAudioError(" + q(e.getMessage()) + ")");
            }
        }).start();
    }

    /** Unisce più file WAV PCM dello stesso formato in un unico file. */
    private static void joinWav(List<File> files, File out) throws Exception {
        byte[] fmt = null;
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        for (File f : files) {
            byte[] b = readAll(f);
            ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
            int pos = 12;
            while (pos + 8 <= b.length) {
                String id = new String(b, pos, 4, "US-ASCII");
                int size = bb.getInt(pos + 4);
                if (size < 0 || pos + 8 + size > b.length) size = b.length - pos - 8;
                if (id.equals("fmt ") && fmt == null) {
                    fmt = new byte[16];
                    System.arraycopy(b, pos + 8, fmt, 0, 16);
                } else if (id.equals("data")) {
                    data.write(b, pos + 8, size);
                }
                pos += 8 + size + (size & 1);
            }
        }
        if (fmt == null) throw new Exception("Audio non valido");
        byte[] pcm = data.toByteArray();
        ByteBuffer h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        h.put("RIFF".getBytes("US-ASCII")).putInt(36 + pcm.length).put("WAVE".getBytes("US-ASCII"));
        h.put("fmt ".getBytes("US-ASCII")).putInt(16).put(fmt);
        h.put("data".getBytes("US-ASCII")).putInt(pcm.length);
        try (FileOutputStream fo = new FileOutputStream(out)) {
            fo.write(h.array());
            fo.write(pcm);
        }
    }

    private static byte[] readAll(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    // ---------- Ponte verso la pagina ----------

    private class Bridge {
        @JavascriptInterface
        public String takeShared() {
            String s = pendingShared;
            pendingShared = "";
            return s;
        }

        @JavascriptInterface
        public boolean ttsReady() { return ttsReady; }

        @JavascriptInterface
        public String voices() {
            JSONArray arr = new JSONArray();
            if (!ttsReady) return arr.toString();
            try {
                List<Voice> list = new ArrayList<>(tts.getVoices());
                Collections.sort(list, (a, b) -> {
                    boolean ia = a.getLocale().getLanguage().equals("it");
                    boolean ib = b.getLocale().getLanguage().equals("it");
                    if (ia != ib) return ia ? -1 : 1;
                    return a.getName().compareTo(b.getName());
                });
                for (Voice v : list) {
                    JSONObject o = new JSONObject();
                    o.put("name", v.getName());
                    o.put("lang", v.getLocale().toLanguageTag());
                    o.put("net", v.isNetworkConnectionRequired());
                    arr.put(o);
                }
            } catch (Exception ignored) {}
            return arr.toString();
        }

        @JavascriptInterface
        public void speak(String text, float rate, String voice, String id) {
            if (!ttsReady) return;
            ui.post(() -> {
                applyVoice(voice, rate);
                tts.speak(text, TextToSpeech.QUEUE_ADD, null, "s:" + id);
            });
        }

        @JavascriptInterface
        public void stop() {
            if (ttsReady) ui.post(() -> tts.stop());
        }

        @JavascriptInterface
        public void saveAudio(String chunksJson, float rate, String voice) {
            if (!ttsReady) return;
            ui.post(() -> {
                try {
                    tts.stop();
                    JSONArray arr = new JSONArray(chunksJson);
                    List<String> list = new ArrayList<>();
                    int max = Math.max(500, TextToSpeech.getMaxSpeechInputLength() - 100);
                    for (int i = 0; i < arr.length(); i++) {
                        String c = arr.getString(i);
                        while (c.length() > max) { list.add(c.substring(0, max)); c = c.substring(max); }
                        if (!c.trim().isEmpty()) list.add(c);
                    }
                    File dir = new File(getCacheDir(), "tts");
                    dir.mkdirs();
                    for (File p : parts) p.delete();
                    parts.clear();
                    fileChunks = list;
                    fileIdx = 0;
                    applyVoice(voice, rate);
                    nextFilePart();
                } catch (Exception e) {
                    js("window.vtAudioError&&window.vtAudioError(" + q(e.getMessage()) + ")");
                }
            });
        }

        @JavascriptInterface
        public void shareText(String text) {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_TEXT, text);
            ui.post(() -> startActivity(Intent.createChooser(send, "Condividi il testo")));
        }

        @JavascriptInterface
        public void copy(String text) {
            ui.post(() -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("VoceTesto", text));
                Toast.makeText(MainActivity.this, "Testo copiato", Toast.LENGTH_SHORT).show();
            });
        }
    }
}
