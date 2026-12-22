package app.asx.adaptercheck;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** Only the bundled planner runs here. The Bluetooth checker is a separate activity. */
public final class DemoActivity extends Activity {
    private WebView browser;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xff0d252f);
        if (Build.VERSION.SDK_INT >= 35) {
            root.setOnApplyWindowInsetsListener((v, w) -> {
                Insets i = w.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return w;
            });
        }
        setContentView(root);
        LinearLayout.LayoutParams fill = new LinearLayout.LayoutParams(-1, 0, 1f);
        try {
            String html = Simulation.populate(readDemo());
            browser = new WebView(this);
            WebSettings prefs = browser.getSettings();
            prefs.setBlockNetworkLoads(true);
            prefs.setAllowFileAccess(false);
            prefs.setAllowContentAccess(false);
            prefs.setDomStorageEnabled(true);
            prefs.setJavaScriptEnabled(true);
            browser.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView v, String url) {
                    return true;
                }
            });
            root.addView(browser, fill);
            browser.loadDataWithBaseURL("https://demo.invalid/", html, "text/html", "UTF-8", null);
        } catch (IOException | RuntimeException e) {
            TextView error = new TextView(this);
            error.setTextColor(Color.WHITE);
            error.setText("Could not load the offline demo. Check Android System WebView.");
            root.addView(error, fill);
        }
        Button check = new Button(this);
        check.setText("Open Bluetooth adapter checker  →");
        check.setAllCaps(false);
        check.setTextColor(0xff0d252f);
        check.setBackgroundColor(0xff8ef1d4);
        check.setOnClickListener(v -> startActivity(new Intent(this, MainActivity.class)));
        root.addView(check, new LinearLayout.LayoutParams(-1, -2));
    }

    private String readDemo() throws IOException {
        try (InputStream input = getAssets().open("index.html")) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = input.read(buf)) != -1) bytes.write(buf, 0, n);
            return bytes.toString("UTF-8");
        }
    }

    @Override protected void onDestroy() {
        if (browser != null && browser.getParent() instanceof LinearLayout) {
            ((LinearLayout)browser.getParent()).removeView(browser);
            browser.destroy();
        }
        super.onDestroy();
    }
}
