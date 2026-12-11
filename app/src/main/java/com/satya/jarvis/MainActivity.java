package com.satya.jarvis;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.AlarmClock;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;

public class MainActivity extends Activity {
    WebView web;
    SpeechRecognizer sr;
    SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("jarvis", MODE_PRIVATE);
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
        }
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.setBackgroundColor(0xFF05080F);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.loadUrl("file:///android_asset/index.html");
        setContentView(web);
    }

    @Override
    protected void onDestroy() {
        if (sr != null) sr.destroy();
        super.onDestroy();
    }

    void js(String code) {
        runOnUiThread(() -> web.evaluateJavascript(code, null));
    }

    void startListen(String lang) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            js("window.__srEnd(-1)");
            return;
        }
        if (sr == null) {
            sr = SpeechRecognizer.createSpeechRecognizer(this);
            sr.setRecognitionListener(new RecognitionListener() {
                public void onResults(Bundle r) {
                    ArrayList<String> l = r.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    String t = (l != null && !l.isEmpty()) ? l.get(0) : "";
                    js("window.__sr(" + JSONObject.quote(t) + ")");
                }
                public void onError(int e) { js("window.__srEnd(" + e + ")"); }
                public void onReadyForSpeech(Bundle p) { js("window.__srStart()"); }
                public void onBeginningOfSpeech() {}
                public void onRmsChanged(float v) {}
                public void onBufferReceived(byte[] b) {}
                public void onEndOfSpeech() {}
                public void onPartialResults(Bundle b) {}
                public void onEvent(int t, Bundle b) {}
            });
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
        sr.startListening(i);
    }

    String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toString("UTF-8");
    }

    Intent findApp(String n) {
        PackageManager pm = getPackageManager();
        for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
            String l = pm.getApplicationLabel(ai).toString().toLowerCase();
            if (l.length() > 2 && (l.contains(n) || n.contains(l))) {
                Intent i = pm.getLaunchIntentForPackage(ai.packageName);
                if (i != null) return i;
            }
        }
        return null;
    }

    class Bridge {
        @JavascriptInterface
        public String getPref(String k) { return prefs.getString(k, ""); }

        @JavascriptInterface
        public void setPref(String k, String v) { prefs.edit().putString(k, v).apply(); }

        @JavascriptInterface
        public void http(final String id, final String url, final String headers, final String body) {
            new Thread(() -> {
                int st = 0;
                String out = "";
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setRequestMethod("POST");
                    c.setConnectTimeout(20000);
                    c.setReadTimeout(60000);
                    c.setDoOutput(true);
                    JSONObject h = new JSONObject(headers);
                    for (Iterator<String> it = h.keys(); it.hasNext();) {
                        String k = it.next();
                        c.setRequestProperty(k, h.getString(k));
                    }
                    OutputStream o = c.getOutputStream();
                    o.write(body.getBytes(StandardCharsets.UTF_8));
                    o.close();
                    st = c.getResponseCode();
                    out = readAll(st >= 400 ? c.getErrorStream() : c.getInputStream());
                } catch (Exception e) {
                    out = String.valueOf(e);
                }
                String b64 = Base64.encodeToString(out.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                js("window.__http(" + JSONObject.quote(id) + "," + st + "," + JSONObject.quote(b64) + ")");
            }).start();
        }

        @JavascriptInterface
        public void listen(final String lang) { runOnUiThread(() -> startListen(lang)); }

        @JavascriptInterface
        public void stopListen() { runOnUiThread(() -> { if (sr != null) sr.cancel(); }); }

        @JavascriptInterface
        public String action(String json) {
            try {
                JSONObject a = new JSONObject(json);
                String t = a.optString("type");
                String arg = a.optString("arg").trim();
                Intent i = null;
                if (t.equals("open_url")) {
                    i = new Intent(Intent.ACTION_VIEW, Uri.parse(arg));
                } else if (t.equals("call")) {
                    i = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(arg.replaceAll("[^0-9+]", ""))));
                } else if (t.equals("alarm")) {
                    i = new Intent(AlarmClock.ACTION_SET_ALARM)
                        .putExtra(AlarmClock.EXTRA_HOUR, a.getInt("hour"))
                        .putExtra(AlarmClock.EXTRA_MINUTES, a.optInt("minute", 0))
                        .putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label", "Jarvis"))
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, true);
                } else if (t.equals("open_app")) {
                    String n = arg.toLowerCase();
                    if (n.contains("camera")) i = new Intent("android.media.action.STILL_IMAGE_CAMERA");
                    else if (n.contains("setting")) i = new Intent(Settings.ACTION_SETTINGS);
                    else i = findApp(n);
                    if (i == null) return arg + " app nahi mila";
                }
                if (i == null) return "";
                final Intent fi = i;
                runOnUiThread(() -> {
                    try { startActivity(fi); } catch (Exception e) { }
                });
                return "ho gaya";
            } catch (Exception e) {
                return "nahi ho paya: " + e.getMessage();
            }
        }
    }
}
