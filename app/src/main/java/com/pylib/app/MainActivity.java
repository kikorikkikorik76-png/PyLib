package com.pylib.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.Toast;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

public class MainActivity extends Activity {
    private static final int SAVE = 1;
    private WebView web;
    private String pending;
    private volatile ServerSocket server;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) pending = state.getString("pending");
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.setWebChromeClient(new WebChromeClient()); // enables confirm()
        web.addJavascriptInterface(new Bridge(), "Android");
        web.loadUrl("file:///android_asset/index.html");
        setContentView(web);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("pending", pending);
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("goBack()", r -> { if (!"true".equals(r)) finish(); });
    }

    @Override
    protected void onDestroy() {
        stop();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req != SAVE || res != RESULT_OK || data == null || pending == null) return;
        try (OutputStream out = getContentResolver().openOutputStream(data.getData(), "wt")) {
            out.write(pending.getBytes(StandardCharsets.UTF_8));
            toast("Файл сохранён");
        } catch (Exception e) {
            toast("Не удалось сохранить: " + e.getMessage());
        }
    }

    private void toast(String s) {
        runOnUiThread(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show());
    }

    private void stop() {
        try { if (server != null) server.close(); } catch (IOException ignored) {}
        server = null;
    }

    private static String localIp() throws SocketException {
        String fallback = null;
        for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            for (InetAddress a : Collections.list(n.getInetAddresses())) {
                if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
                // Wi-Fi / hotspot first, mobile data and VPN are not reachable from the PC
                if (n.getName().startsWith("wlan") || n.getName().startsWith("ap")) return a.getHostAddress();
                fallback = a.getHostAddress();
            }
        }
        return fallback;
    }

    private static void serve(ServerSocket s, String path, String name, byte[] body) {
        while (!s.isClosed()) {
            try (Socket c = s.accept()) {
                c.setSoTimeout(3000);
                String line = new BufferedReader(new InputStreamReader(c.getInputStream())).readLine();
                OutputStream out = c.getOutputStream();
                if (line != null && line.startsWith("GET " + path + " ")) {
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/x-python; charset=utf-8\r\n"
                            + "Content-Disposition: attachment; filename=\"" + name + "\"\r\n"
                            + "Content-Length: " + body.length + "\r\nConnection: close\r\n\r\n").getBytes());
                    out.write(body);
                } else {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes());
                }
                out.flush();
            } catch (IOException ignored) {}
        }
    }

    private class Bridge {
        @JavascriptInterface
        public void save(String name, String code) {
            runOnUiThread(() -> {
                pending = code;
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/octet-stream") // keeps the .py extension
                        .putExtra(Intent.EXTRA_TITLE, name + ".py");
                startActivityForResult(i, SAVE);
            });
        }

        @JavascriptInterface
        public void share(String name, String code) {
            try {
                File dir = new File(getCacheDir(), "share");
                dir.mkdirs();
                try (OutputStream out = new FileOutputStream(new File(dir, name + ".py"))) {
                    out.write(code.getBytes(StandardCharsets.UTF_8));
                }
                Uri uri = Uri.parse("content://com.pylib.app.share/" + name + ".py");
                Intent i = new Intent(Intent.ACTION_SEND).setType("text/x-python")
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                i.setClipData(ClipData.newRawUri(name, uri));
                startActivity(Intent.createChooser(i, "Отправить " + name + ".py"));
            } catch (Exception e) {
                toast("Не удалось отправить: " + e.getMessage());
            }
        }

        @JavascriptInterface
        public String startServer(String name, String code) {
            stop();
            try {
                String ip = localIp();
                if (ip == null) return "";
                ServerSocket s = new ServerSocket(0);
                server = s;
                String path = "/" + name + ".py";
                byte[] body = code.getBytes(StandardCharsets.UTF_8);
                new Thread(() -> serve(s, path, name + ".py", body)).start();
                return "http://" + ip + ":" + s.getLocalPort() + path;
            } catch (IOException e) {
                return "";
            }
        }

        @JavascriptInterface
        public void stopServer() { stop(); }
    }
}
