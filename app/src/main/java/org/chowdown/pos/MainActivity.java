package org.chowdown.pos;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.Locale;

public class MainActivity extends AppCompatActivity {

    private static final String PREFS_NAME = "chowdown_license_prefs";
    private static final String KEY_ACTIVATED_KEY = "activated_license_key";
    private static final String KEY_EXPIRES_AT = "license_expires_at";
    private static final String KEY_PERIOD_DAYS = "license_period_days";
    private static final String KEY_STARTED_AT = "license_started_at";

    private WebView webView;
    private File dataDir;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        dataDir = new File(getFilesDir(), "Chowdown_Data");
        if (!dataDir.exists()) {
            dataDir.mkdirs();
        }

        if (isLicenseValid()) {
            launchPosApp();
        } else {
            showLicenseActivationScreen();
        }
    }

    private String getChowdownDeviceId() {
        String androidId = Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
        if (androidId == null || androidId.trim().isEmpty()) {
            androidId = "UNKNOWN_DEVICE";
        }
        return androidId.trim().toUpperCase(Locale.US);
    }

    private void syncFromLicenseConfigJson() {
        try {
            File licFile = new File(dataDir, "license_config.json");
            if (!licFile.exists()) return;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new FileReader(licFile))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
            }
            JSONObject obj = new JSONObject(sb.toString());
            String jsonExp = obj.optString("expires_at", "").trim();
            String jsonKey = obj.optString("license_key", "").trim();
            String jsonStart = obj.optString("started_at", "").trim();
            int jsonDays = obj.optInt("period_days", 0);

            if (!jsonExp.isEmpty()) {
                SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
                String currentExp = prefs.getString(KEY_EXPIRES_AT, "");
                if (currentExp.isEmpty() || jsonExp.compareTo(currentExp) >= 0) {
                    SharedPreferences.Editor ed = prefs.edit();
                    if (!jsonKey.isEmpty()) ed.putString(KEY_ACTIVATED_KEY, jsonKey);
                    if (!jsonStart.isEmpty()) ed.putString(KEY_STARTED_AT, jsonStart);
                    ed.putString(KEY_EXPIRES_AT, jsonExp);
                    if (jsonDays > 0) ed.putInt(KEY_PERIOD_DAYS, jsonDays);
                    ed.apply();
                }
            }
        } catch (Exception ignored) {
        }
    }

    private boolean isLicenseValid() {
        syncFromLicenseConfigJson();
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String savedKey = prefs.getString(KEY_ACTIVATED_KEY, "");
        String expiresAtStr = prefs.getString(KEY_EXPIRES_AT, "");
        int periodDays = prefs.getInt(KEY_PERIOD_DAYS, 0);
        String startedAtStr = prefs.getString(KEY_STARTED_AT, "");

        if (savedKey == null || savedKey.trim().isEmpty() || expiresAtStr.isEmpty()) {
            return false;
        }

        try {
            LocalDate expDate = LocalDate.parse(expiresAtStr);
            if (LocalDate.now().isAfter(expDate)) {
                return false;
            }
            writeLicenseConfigJson(savedKey, startedAtStr, expiresAtStr, periodDays > 0 ? periodDays : 30);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void showLicenseActivationScreen() {
        final String deviceId = getChowdownDeviceId();

        ScrollView scrollView = new ScrollView(this);
        scrollView.setFillViewport(true);
        scrollView.setBackgroundColor(Color.parseColor("#09090B"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = dp(24);
        root.setPadding(pad, dp(40), pad, pad);
        scrollView.addView(root);

        TextView title = new TextView(this);
        title.setText("CHOWDOWN POS");
        title.setTextColor(Color.parseColor("#FACC15"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        title.setTypeface(null, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("License Activation Required");
        subtitle.setTextColor(Color.parseColor("#E4E4E7"));
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        subtitle.setGravity(Gravity.CENTER);
        subtitle.setPadding(0, dp(6), 0, dp(24));
        root.addView(subtitle);

        LinearLayout idCard = new LinearLayout(this);
        idCard.setOrientation(LinearLayout.VERTICAL);
        idCard.setBackgroundColor(Color.parseColor("#18181B"));
        idCard.setPadding(dp(18), dp(18), dp(18), dp(18));
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.setMargins(0, 0, 0, dp(20));
        idCard.setLayoutParams(cardParams);
        root.addView(idCard);

        TextView idLabel = new TextView(this);
        idLabel.setText("YOUR DEVICE ID:");
        idLabel.setTextColor(Color.parseColor("#A1A1AA"));
        idLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        idLabel.setTypeface(null, Typeface.BOLD);
        idCard.addView(idLabel);

        TextView idValue = new TextView(this);
        idValue.setText(deviceId);
        idValue.setTextColor(Color.parseColor("#FACC15"));
        idValue.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        idValue.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        idValue.setTextIsSelectable(true);
        idValue.setPadding(0, dp(8), 0, dp(14));
        idCard.addView(idValue);

        Button copyBtn = new Button(this);
        copyBtn.setText("📋 Copy Device ID");
        copyBtn.setTextColor(Color.BLACK);
        copyBtn.setBackgroundColor(Color.parseColor("#FACC15"));
        copyBtn.setTypeface(null, Typeface.BOLD);
        copyBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        copyBtn.setPadding(dp(16), dp(12), dp(16), dp(12));
        copyBtn.setOnClickListener(v -> {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                ClipData clip = ClipData.newPlainText("Chowdown Device ID", deviceId);
                clipboard.setPrimaryClip(clip);
                Toast.makeText(this, "Device ID copied: " + deviceId, Toast.LENGTH_SHORT).show();
            }
        });
        idCard.addView(copyBtn);

        TextView keyLabel = new TextView(this);
        keyLabel.setText("Enter License Key:");
        keyLabel.setTextColor(Color.parseColor("#FAFAFA"));
        keyLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        keyLabel.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams keyLblParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        keyLblParams.setMargins(0, 0, 0, dp(8));
        keyLabel.setLayoutParams(keyLblParams);
        root.addView(keyLabel);

        EditText keyInput = new EditText(this);
        keyInput.setHint("Paste your license key here");
        keyInput.setHintTextColor(Color.parseColor("#71717A"));
        keyInput.setTextColor(Color.WHITE);
        keyInput.setBackgroundColor(Color.parseColor("#27272A"));
        keyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        keyInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        keyInput.setPadding(dp(14), dp(14), dp(14), dp(14));
        LinearLayout.LayoutParams inputParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inputParams.setMargins(0, 0, 0, dp(16));
        keyInput.setLayoutParams(inputParams);
        root.addView(keyInput);

        TextView statusText = new TextView(this);
        statusText.setTextColor(Color.parseColor("#FCA5A5"));
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        statusText.setPadding(0, 0, 0, dp(12));
        root.addView(statusText);

        Button activateBtn = new Button(this);
        activateBtn.setText("✅ Activate License");
        activateBtn.setTextColor(Color.WHITE);
        activateBtn.setBackgroundColor(Color.parseColor("#16A34A"));
        activateBtn.setTypeface(null, Typeface.BOLD);
        activateBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        activateBtn.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams actParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        activateBtn.setLayoutParams(actParams);

        activateBtn.setOnClickListener(v -> {
            String enteredKey = keyInput.getText().toString().trim();
            if (enteredKey.isEmpty()) {
                statusText.setText("Please enter a valid license key.");
                return;
            }
            ActivationResult result = verifyAndParseKey(deviceId, enteredKey);
            if (!result.valid) {
                statusText.setText(result.errorMessage);
                return;
            }

            SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
            prefs.edit()
                    .putString(KEY_ACTIVATED_KEY, enteredKey)
                    .putString(KEY_STARTED_AT, result.startedAt)
                    .putString(KEY_EXPIRES_AT, result.expiresAt)
                    .putInt(KEY_PERIOD_DAYS, result.periodDays)
                    .apply();

            writeLicenseConfigJson(enteredKey, result.startedAt, result.expiresAt, result.periodDays);
            Toast.makeText(this, "Activated for " + result.periodDays + " day(s)!", Toast.LENGTH_LONG).show();
            launchPosApp();
        });
        root.addView(activateBtn);

        setContentView(scrollView);
    }

    private static class ActivationResult {
        boolean valid;
        int periodDays;
        String startedAt;
        String expiresAt;
        String errorMessage;
    }

    private ActivationResult verifyAndParseKey(String deviceId, String rawKey) {
        ActivationResult res = new ActivationResult();
        res.valid = false;
        res.errorMessage = "Invalid license key for this Device ID.";

        try {
            String normalized = rawKey.trim().toUpperCase(Locale.US);
            String[] parts = normalized.split("-");
            String pepper = BuildConfig.LICENSE_PEPPER;

            int days = -1;
            String providedSig = "";

            if (parts.length == 2) {
                days = Integer.parseInt(parts[0].replaceAll("[^0-9]", ""));
                providedSig = parts[1];
            } else if (parts.length >= 3) {
                days = Integer.parseInt(parts[parts.length - 2].replaceAll("[^0-9]", ""));
                providedSig = parts[parts.length - 1];
            } else {
                return res;
            }

            if (days < 1 || days > 3650 || providedSig.isEmpty()) {
                return res;
            }

            String[] candidates = new String[]{
                    deviceId + ":" + days + ":" + pepper,
                    deviceId + "|" + days + "|" + pepper,
                    deviceId + "-" + days + "-" + pepper,
                    deviceId + days + pepper
            };

            boolean matched = false;
            for (String payload : candidates) {
                String fullHash = sha256Hex(payload).toUpperCase(Locale.US);
                if (fullHash.startsWith(providedSig) && providedSig.length() >= 8) {
                    matched = true;
                    break;
                }
            }

            if (!matched) {
                return res;
            }

            LocalDate today = LocalDate.now();
            LocalDate expDate = today.plusDays(days);

            res.valid = true;
            res.periodDays = days;
            res.startedAt = today.toString();
            res.expiresAt = expDate.toString();
            res.errorMessage = "";
            return res;
        } catch (Exception e) {
            return res;
        }
    }

    private String sha256Hex(String input) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) {
            sb.append(String.format(Locale.US, "%02x", b));
        }
        return sb.toString();
    }

    private void writeLicenseConfigJson(String key, String startedAt, String expiresAt, int periodDays) {
        try {
            File licFile = new File(dataDir, "license_config.json");
            JSONObject obj = new JSONObject();
            obj.put("device_id", getChowdownDeviceId());
            obj.put("license_key", key);
            obj.put("started_at", startedAt);
            obj.put("expires_at", expiresAt);
            obj.put("period_days", periodDays);
            obj.put("license_days", periodDays);
            try (FileWriter writer = new FileWriter(licFile, false)) {
                writer.write(obj.toString());
            }
        } catch (Exception ignored) {
        }
    }

    private void launchPosApp() {
        startPythonServer();

        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient());
        setContentView(webView);

        webView.postDelayed(() -> webView.loadUrl("http://127.0.0.1:8080/"), 900);
    }

    private void startPythonServer() {
        new Thread(() -> {
            try {
                if (!Python.isStarted()) {
                    Python.start(new AndroidPlatform(this));
                }
                Python py = Python.getInstance();
                PyObject osModule = py.getModule("os");
                PyObject environ = osModule.get("environ");
                environ.callAttr("__setitem__", "POS_DATA_DIR", dataDir.getAbsolutePath());
                environ.callAttr("__setitem__", "POS_APP_VERSION", "v" + BuildConfig.VERSION_NAME);
                environ.callAttr("__setitem__", "POS_DEVICE_ID", getChowdownDeviceId());
                environ.callAttr("__setitem__", "POS_LICENSE_PEPPER", BuildConfig.LICENSE_PEPPER);

                SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
                int periodDays = prefs.getInt(KEY_PERIOD_DAYS, 30);
                String expiresAt = prefs.getString(KEY_EXPIRES_AT, "");
                if (periodDays > 0) {
                    environ.callAttr("__setitem__", "POS_PERIOD_DAYS", String.valueOf(periodDays));
                }
                if (expiresAt != null && !expiresAt.isEmpty()) {
                    environ.callAttr("__setitem__", "POS_EXPIRY_DATE", expiresAt);
                }

                PyObject serverMod = py.getModule("pos_server");
                serverMod.callAttr("start_server");
            } catch (Exception e) {
                e.printStackTrace();
            }
        }).start();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }
}
