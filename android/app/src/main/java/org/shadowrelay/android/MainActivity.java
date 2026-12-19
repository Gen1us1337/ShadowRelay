package org.shadowrelay.android;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private static final int REQ_VPN = 1001;
    private static final int REQ_FILE = 1002;
    private static final int REQ_NOTIFICATION = 1003;
    private static final int REQ_RULES_IMPORT = 1004;
    private static final int REQ_RULES_EXPORT = 1005;
    private WebView web;
    private RelayApp app;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        app = RelayApp.get(this);
        applySystemBars(app.config().theme);
        web = new WebView(this);
        web.setBackgroundColor(Color.TRANSPARENT);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setTextZoom(100);
        settings.setMediaPlaybackRequiresUserGesture(false);
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl() == null ? "" : request.getUrl().toString();
                return !url.startsWith("file:///android_asset/");
            }
        });
        web.addJavascriptInterface(new Bridge(), "ShadowBridge");
        WebView.setWebContentsDebuggingEnabled(true);
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIFICATION);
        }
    }

    private void applySystemBars(String theme) {
        int bg = ThemeColors.background(theme);
        Window window = getWindow();
        window.setStatusBarColor(bg);
        window.setNavigationBarColor(bg);
        int flags = window.getDecorView().getSystemUiVisibility();
        if (ThemeColors.isLight(theme)) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        } else {
            flags &= ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        window.getDecorView().setSystemUiVisibility(flags);
    }

    private void toggleVpn() {
        if (app.isVpnRunning() || app.isVpnStarting()) {
            startService(new Intent(this, ShadowVpnService.class).setAction(ShadowVpnService.ACTION_STOP));
            app.log("正在断开 VPN…");
            return;
        }
        if (!app.isConfigured()) {
            app.clearError();
            app.log("请先导入 client-bootstrap.json");
            toast("请先在“设置”里导入 client-bootstrap.json");
            return;
        }
        app.clearError();
        Intent prepare = VpnService.prepare(this);
        if (prepare != null) {
            startActivityForResult(prepare, REQ_VPN);
        } else {
            launchVpn();
        }
    }

    private void launchVpn() {
        app.setVpnStarting(true);
        app.clearError();
        app.log("正在启动 VPN…");
        Intent intent = new Intent(this, ShadowVpnService.class).setAction(ShadowVpnService.ACTION_START);
        startForegroundService(intent);
    }

    private void pickBootstrap() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQ_FILE);
    }

    private void pickRulesImport() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQ_RULES_IMPORT);
    }

    private void exportRules() {
        if (!app.isConfigured()) {
            app.log("请先导入 client-bootstrap.json 后再导出规则");
            toast("请先导入连接配置，再导出当前分流规则");
            return;
        }
        if (app.isBusy()) {
            toast(app.isBusy() ? "正在处理其他操作，请稍候" : "请稍候");
            return;
        }
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, "shadowrelay-rules.json");
        startActivityForResult(intent, REQ_RULES_EXPORT);
    }

    private void writeRulesExport(Uri uri) throws Exception {
        String json = app.exportRulesJson();
        try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
            if (out == null) {
                throw new IllegalStateException("无法写入所选文件");
            }
            out.write(json.getBytes(StandardCharsets.UTF_8));
            out.write('\n');
            out.flush();
        }
        app.log("已导出分流规则 JSON：" + app.config().domains.size() + " 个域名，端口 "
                + RelayConfig.normalizePorts(app.config().ports));
        toast("已导出当前规则：" + app.config().domains.size() + " 个域名");
    }

    private String readUri(Uri uri) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) {
                throw new IllegalArgumentException("无法读取所选文件");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
                if (out.size() > 512 * 1024) {
                    throw new IllegalArgumentException("导入文件过大（超过 512 KiB）");
                }
            }
            return out.toString("UTF-8");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) {
                launchVpn();
            } else {
                app.setVpnStarting(false);
                app.clearError();
                app.log("未获得 VPN 权限");
                toast("必须允许 ShadowRelay 创建 VPN 连接才能代理全部浏览器");
            }
            return;
        }
        if (requestCode == REQ_FILE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            try {
                String text = readUri(data.getData());
                app.importBootstrap(text);
                toast("导入成功：" + app.config().serverHost + ":" + app.config().serverPort
                        + " · 规则 " + app.config().domains.size() + " 条");
            } catch (Exception e) {
                String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                app.log("导入失败：" + msg);
                toast("导入失败：" + msg);
            }
            return;
        }
        if (requestCode == REQ_RULES_IMPORT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            try {
                String text = readUri(data.getData());
                if (app.isBusy()) {
                    toast("正在处理其他操作，请稍候再导入规则");
                } else {
                    app.importRulesAsync(text);
                    toast("正在导入规则…" + (app.isVpnRunning() ? "将先热同步到服务器" : "将保存到本机"));
                }
            } catch (Exception e) {
                String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                app.log("规则文件读取失败：" + msg);
                toast("规则文件读取失败：" + msg);
            }
            return;
        }
        if (requestCode == REQ_RULES_EXPORT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            try {
                writeRulesExport(data.getData());
            } catch (Exception e) {
                String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                app.log("规则文件导出失败：" + msg);
                toast("导出失败：" + msg);
            }
        }
    }

    private void toast(String message) {
        if (web == null) {
            return;
        }
        final String js;
        try {
            js = "window.onNativeToast && window.onNativeToast(" + JSONObject.quote(message) + ")";
        } catch (Exception e) {
            return;
        }
        web.post(() -> web.evaluateJavascript(js, null));
    }

    @Override
    public void onBackPressed() {
        if (web == null) {
            super.onBackPressed();
            return;
        }
        web.evaluateJavascript("(window.handleAndroidBack && window.handleAndroidBack()) ? '1' : '0'", value -> {
            if (!"\"1\"".equals(value)) {
                finish();
            }
        });
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.removeJavascriptInterface("ShadowBridge");
        }
        super.onDestroy();
    }

    public final class Bridge {
        @JavascriptInterface
        public String getState() {
            return app.stateJson();
        }

        @JavascriptInterface
        public void toggleVpn() {
            runOnUiThread(MainActivity.this::toggleVpn);
        }

        @JavascriptInterface
        public void pickBootstrap() {
            runOnUiThread(MainActivity.this::pickBootstrap);
        }

        @JavascriptInterface
        public void pickRules() {
            runOnUiThread(MainActivity.this::pickRulesImport);
        }

        @JavascriptInterface
        public void exportRules() {
            runOnUiThread(MainActivity.this::exportRules);
        }

        @JavascriptInterface
        public void addDomain(String domain) {
            app.addDomainAsync(domain);
        }

        @JavascriptInterface
        public void removeDomain(String domain) {
            app.removeDomainAsync(domain);
        }

        @JavascriptInterface
        public void setPorts(String ports) {
            app.setPortsAsync(ports);
        }

        @JavascriptInterface
        public void testNode() {
            app.testNodeAsync();
        }

        @JavascriptInterface
        public void setTheme(String theme) {
            app.setTheme(theme);
            runOnUiThread(() -> applySystemBars(theme));
        }
    }
}
