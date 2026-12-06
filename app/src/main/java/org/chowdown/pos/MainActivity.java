package org.chowdown.pos;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Message;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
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
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends AppCompatActivity {

    private static final String PREFS_NAME = "chowdown_license_prefs";
    private static final String KEY_ACTIVATED_KEY = "activated_license_key";
    private static final String KEY_EXPIRES_AT = "license_expires_at";
    private static final String KEY_EXPIRY_YYYYMMDD = "license_expiry_yyyymmdd";
    private static final String KEY_PERIOD_DAYS = "license_period_days";
    private static final String KEY_STARTED_AT = "license_started_at";
    private static final String KEY_LAST_SEEN_DATE = "last_seen_date_yyyymmdd";

    private WebView webView;
    private TextView loadingBanner;
    private File dataDir;
    private volatile boolean pageLoaded = false;
    private volatile int activeServerPort = 8080;
    private final AtomicBoolean serverBootInProgress = new AtomicBoolean(false);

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

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
            // Automatically recover if Android killed the background server or WebView overnight
            new Thread(() -> {
                int healthyPort = findHealthyServerPort();
                if (healthyPort == -1) {
                    runOnUiThread(() -> {
                        if (loadingBanner != null) {
                            loadingBanner.setText("Reconnecting Chowdown POS...");
                            loadingBanner.setVisibility(ViewGroup.VISIBLE);
                        }
                    });
                    pageLoaded = false;
                    startPythonServer(loadingBanner);
                } else {
                    activeServerPort = healthyPort;
                    String targetBase = "http://127.0.0.1:" + healthyPort;
                    runOnUiThread(() -> {
                        if (webView == null || isFinishing() || isDestroyed()) return;
                        String currentUrl = webView.getUrl();
                        if (currentUrl == null || !currentUrl.startsWith(targetBase)) {
                            pageLoaded = false;
                            webView.loadUrl(targetBase + "/");
                        } else if (loadingBanner != null) {
                            loadingBanner.setVisibility(ViewGroup.GONE);
                        }
                    });
                }
            }, "ChowdownResumeWatchdog").start();
        }
    }

    @Override
    protected void onPause() {
        if (webView != null) {
            webView.onPause();
        }
        super.onPause();
    }

    private String getRawAndroidId() {
        String androidId = Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
        if (androidId == null || androidId.trim().isEmpty()) {
            return "unknown_device";
        }
        return androidId.trim();
    }

    private String getChowdownDeviceId() {
        return getRawAndroidId().toUpperCase(Locale.US);
    }

    private boolean matchesAnyDeviceSignature(String expiryStr, String candidateSig) {
        if (expiryStr == null || candidateSig == null || candidateSig.isEmpty()) {
            return false;
        }
        String rawSig = computeShortHmac(getRawAndroidId(), expiryStr);
        String lowerSig = computeShortHmac(getChowdownDeviceId().toLowerCase(Locale.US), expiryStr);
        String upperSig = computeShortHmac(getChowdownDeviceId(), expiryStr);

        return constantTimeEquals(rawSig, candidateSig)
                || constantTimeEquals(lowerSig, candidateSig)
                || constantTimeEquals(upperSig, candidateSig);
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) {
            return false;
        }
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8));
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
            String jsonKey = obj.optString("license_key", "").trim().toUpperCase(Locale.US);
            String jsonExp = obj.optString("expires_at", "").trim();
            String jsonStart = obj.optString("started_at", "").trim();
            int jsonDays = obj.optInt("period_days", 0);

            SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
            String currentExp = prefs.getString(KEY_EXPIRES_AT, "");

            if (!jsonKey.isEmpty() && jsonKey.contains("-")) {
                String[] parts = jsonKey.split("-");
                if (parts.length == 2 && parts[0].trim().matches("\\d{8}") && parts[1].trim().length() == 12) {
                    String yyyymmdd = parts[0].trim();
                    String isoExp = yyyymmddToIso(yyyymmdd);
                    if (currentExp.isEmpty() || (isoExp != null && isoExp.compareTo(currentExp) >= 0)) {
                        SharedPreferences.Editor ed = prefs.edit();
                        ed.putString(KEY_ACTIVATED_KEY, jsonKey);
                        ed.putString(KEY_EXPIRY_YYYYMMDD, yyyymmdd);
                        if (isoExp != null) ed.putString(KEY_EXPIRES_AT, isoExp);
                        if (!jsonStart.isEmpty()) ed.putString(KEY_STARTED_AT, jsonStart);
                        if (jsonDays > 0) ed.putInt(KEY_PERIOD_DAYS, jsonDays);
                        ed.apply();
                    }
                    return;
                }
            }

            if (!jsonExp.isEmpty()) {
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
        Date todayDate = getTodayDateOnly();
        String todayStr = formatYyyyMmDd(todayDate);

        String lastSeenStr = prefs.getString(KEY_LAST_SEEN_DATE, null);
        if (lastSeenStr != null) {
            Date lastSeenDate = parseYyyyMmDd(lastSeenStr);
            if (lastSeenDate != null && todayDate.before(lastSeenDate)) {
                return false;
            }
        }

        LocalDate todayLocal = LocalDate.now();
        String savedKey = prefs.getString(KEY_ACTIVATED_KEY, "");
        if (savedKey != null && savedKey.trim().contains("-")) {
            String normalizedKey = savedKey.trim().toUpperCase(Locale.US);
            String[] parts = normalizedKey.split("-");
            if (parts.length == 2 && parts[0].trim().matches("\\d{8}")) {
                String expiryStr = parts[0].trim();
                String savedSig = parts[1].trim();
                Date expiryDate = parseYyyyMmDd(expiryStr);
                if (expiryDate == null || todayDate.after(expiryDate)) {
                    return false;
                }
                if (!matchesAnyDeviceSignature(expiryStr, savedSig)) {
                    return false;
                }

                String updatedLastSeen = (lastSeenStr == null || todayStr.compareTo(lastSeenStr) > 0)
                        ? todayStr
                        : lastSeenStr;
                LocalDate expLocal = LocalDate.parse(expiryStr, DateTimeFormatter.ofPattern("yyyyMMdd"));
                int daysLeft = Math.max(0, (int) ChronoUnit.DAYS.between(todayLocal, expLocal));
                String startedAt = prefs.getString(KEY_STARTED_AT, todayLocal.toString());
                int periodDays = prefs.getInt(KEY_PERIOD_DAYS, Math.max(1, daysLeft));
                String isoExp = expLocal.toString();

                prefs.edit()
                        .putString(KEY_ACTIVATED_KEY, normalizedKey)
                        .putString(KEY_EXPIRY_YYYYMMDD, expiryStr)
                        .putString(KEY_EXPIRES_AT, isoExp)
                        .putInt(KEY_PERIOD_DAYS, periodDays)
                        .putString(KEY_LAST_SEEN_DATE, updatedLastSeen)
                        .apply();

                writeLicenseConfigJson(normalizedKey, startedAt, isoExp, periodDays);
                return true;
            }
        }

        String isoExp = prefs.getString(KEY_EXPIRES_AT, "");
        if (isoExp != null && !isoExp.trim().isEmpty()) {
            try {
                LocalDate expLocal = LocalDate.parse(isoExp.trim().substring(0, 10));
                if (todayLocal.isAfter(expLocal)) {
                    return false;
                }
                String updatedLastSeen = (lastSeenStr == null || todayStr.compareTo(lastSeenStr) > 0)
                        ? todayStr
                        : lastSeenStr;
                int daysLeft = Math.max(0, (int) ChronoUnit.DAYS.between(todayLocal, expLocal));
                String startedAt = prefs.getString(KEY_STARTED_AT, todayLocal.toString());
                int periodDays = prefs.getInt(KEY_PERIOD_DAYS, Math.max(1, daysLeft));
                String yyyymmdd = expLocal.format(DateTimeFormatter.ofPattern("yyyyMMdd"));
                String keyToKeep = (savedKey != null && !savedKey.trim().isEmpty()) ? savedKey.trim().toUpperCase(Locale.US) : "";

                prefs.edit()
                        .putString(KEY_EXPIRY_YYYYMMDD, yyyymmdd)
                        .putString(KEY_EXPIRES_AT, expLocal.toString())
                        .putInt(KEY_PERIOD_DAYS, periodDays)
                        .putString(KEY_LAST_SEEN_DATE, updatedLastSeen)
                        .apply();

                writeLicenseConfigJson(keyToKeep, startedAt, expLocal.toString(), periodDays);
                return true;
            } catch (Exception ignored) {
                return false;
            }
        }

        return false;
    }

    private void showLicenseActivationScreen() {
        final String displayDeviceId = getChowdownDeviceId();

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
        idValue.setText(displayDeviceId);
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
                ClipData clip = ClipData.newPlainText("Chowdown Device ID", displayDeviceId);
                clipboard.setPrimaryClip(clip);
                Toast.makeText(this, "Device ID copied: " + displayDeviceId, Toast.LENGTH_SHORT).show();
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
        keyInput.setHint("YYYYMMDD-XXXXXXXXXXXX");
        keyInput.setHintTextColor(Color.parseColor("#71717A"));
        keyInput.setTextColor(Color.WHITE);
        keyInput.setBackgroundColor(Color.parseColor("#27272A"));
        keyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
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
            ActivationResult result = verifyAndParseKey(enteredKey);
            if (!result.valid) {
                statusText.setText(result.errorMessage);
                return;
            }

            SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
            prefs.edit()
                    .putString(KEY_ACTIVATED_KEY, result.normalizedKey)
                    .putString(KEY_EXPIRY_YYYYMMDD, result.expiryYyyymmdd)
                    .putString(KEY_STARTED_AT, result.startedAt)
                    .putString(KEY_EXPIRES_AT, result.expiresAt)
                    .putInt(KEY_PERIOD_DAYS, result.periodDays)
                    .putString(KEY_LAST_SEEN_DATE, result.todayYyyymmdd)
                    .apply();

            writeLicenseConfigJson(result.normalizedKey, result.startedAt, result.expiresAt, result.periodDays);
            Toast.makeText(this, "License activated successfully.", Toast.LENGTH_LONG).show();
            launchPosApp();
        });
        root.addView(activateBtn);

        setContentView(scrollView);
    }

    private static class ActivationResult {
        boolean valid;
        String normalizedKey;
        String expiryYyyymmdd;
        String todayYyyymmdd;
        int periodDays;
        String startedAt;
        String expiresAt;
        String errorMessage;
    }

    private ActivationResult verifyAndParseKey(String rawKey) {
        ActivationResult res = new ActivationResult();
        res.valid = false;
        res.errorMessage = "Invalid license key for this Device ID.";

        if (rawKey == null || rawKey.trim().isEmpty()) {
            res.errorMessage = "Please enter a license key.";
            return res;
        }

        String normalizedKey = rawKey.trim().toUpperCase(Locale.US);
        String[] parts = normalizedKey.split("-");
        if (parts.length != 2) {
            res.errorMessage = "Invalid key format.";
            return res;
        }

        String expiryStr = parts[0].trim();
        String providedSig = parts[1].trim();

        if (!expiryStr.matches("\\d{8}") || providedSig.length() != 12) {
            res.errorMessage = "Invalid key format or length.";
            return res;
        }

        Date expiryDate = parseYyyyMmDd(expiryStr);
        Date todayDate = getTodayDateOnly();
        String todayStr = formatYyyyMmDd(todayDate);

        if (expiryDate == null) {
            res.errorMessage = "Invalid expiration date in key.";
            return res;
        }

        if (!matchesAnyDeviceSignature(expiryStr, providedSig)) {
            res.errorMessage = "License key does not match this device.";
            return res;
        }

        if (todayDate.after(expiryDate)) {
            res.errorMessage = "This license key has expired.";
            return res;
        }

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String lastSeenStr = prefs.getString(KEY_LAST_SEEN_DATE, null);
        if (lastSeenStr != null) {
            Date lastSeenDate = parseYyyyMmDd(lastSeenStr);
            if (lastSeenDate != null && todayDate.before(lastSeenDate)) {
                res.errorMessage = "System clock change detected. Please check device date.";
                return res;
            }
        }

        LocalDate todayLocal = LocalDate.now();
        LocalDate expLocal = LocalDate.parse(expiryStr, DateTimeFormatter.ofPattern("yyyyMMdd"));
        int daysLeft = Math.max(1, (int) ChronoUnit.DAYS.between(todayLocal, expLocal));

        res.valid = true;
        res.normalizedKey = normalizedKey;
        res.expiryYyyymmdd = expiryStr;
        res.todayYyyymmdd = todayStr;
        res.periodDays = daysLeft;
        res.startedAt = todayLocal.toString();
        res.expiresAt = expLocal.toString();
        res.errorMessage = "";
        return res;
    }

    private static String computeShortHmac(String deviceId, String expiryStr) {
        try {
            String cleanId = deviceId == null ? "" : deviceId.trim();
            String pepper = BuildConfig.LICENSE_PEPPER == null ? "" : BuildConfig.LICENSE_PEPPER.trim();
            String payload = cleanId + ":" + expiryStr + ":" + pepper;
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashBytes = digest.digest(payload.getBytes(StandardCharsets.UTF_8));
            String hex = bytesToHex(hashBytes).toUpperCase(Locale.US);
            return hex.substring(0, 12);
        } catch (Exception e) {
            return "";
        }
    }

    private static String yyyymmddToIso(String yyyymmdd) {
        try {
            LocalDate d = LocalDate.parse(yyyymmdd, DateTimeFormatter.ofPattern("yyyyMMdd"));
            return d.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static Date getTodayDateOnly() {
        String todayStr = new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
        return parseYyyyMmDd(todayStr);
    }

    private static String formatYyyyMmDd(Date date) {
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(date);
    }

    private static Date parseYyyyMmDd(String yyyymmdd) {
        try {
            SimpleDateFormat sdf = new SimpleDateFormat("yyyyMMdd", Locale.US);
            sdf.setLenient(false);
            return sdf.parse(yyyymmdd);
        } catch (ParseException e) {
            return null;
        }
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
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

    private boolean handleExternalUrl(String url) {
        if (url == null || url.trim().isEmpty()) {
            return false;
        }
        String lower = url.trim().toLowerCase(Locale.US);
        boolean isExternalAppUrl = lower.startsWith("whatsapp://")
                || lower.startsWith("https://wa.me/")
                || lower.startsWith("http://wa.me/")
                || lower.startsWith("https://api.whatsapp.com/")
                || lower.startsWith("rawbt:");

        if (!isExternalAppUrl) {
            return false;
        }

        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            String msg = lower.startsWith("rawbt:")
                    ? "RawBT is not installed on this device."
                    : "WhatsApp is not installed on this device.";
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        }
        return true;
    }

    private int findHealthyServerPort() {
        for (int port = 8080; port <= 8085; port++) {
            HttpURLConnection conn = null;
            try {
                URL url = new URL("http://127.0.0.1:" + port + "/api/version");
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(400);
                conn.setReadTimeout(400);
                conn.setRequestMethod("GET");
                if (conn.getResponseCode() == 200) {
                    return port;
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        return -1;
    }

    private void launchPosApp() {
        pageLoaded = false;

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setBackgroundColor(Color.parseColor("#09090B"));

        loadingBanner = new TextView(this);
        loadingBanner.setText("Starting Chowdown POS...");
        loadingBanner.setTextColor(Color.parseColor("#FACC15"));
        loadingBanner.setBackgroundColor(Color.parseColor("#18181B"));
        loadingBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        loadingBanner.setTypeface(null, Typeface.BOLD);
        loadingBanner.setGravity(Gravity.CENTER);
        loadingBanner.setPadding(dp(12), dp(12), dp(12), dp(12));
        loadingBanner.setOnClickListener(v -> {
            loadingBanner.setText("Retrying POS connection...");
            pageLoaded = false;
            startPythonServer(loadingBanner);
        });
        container.addView(loadingBanner, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#09090B"));
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setSupportMultipleWindows(true);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String targetUrl = (request != null && request.getUrl() != null)
                        ? request.getUrl().toString()
                        : "";
                return handleExternalUrl(targetUrl);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleExternalUrl(url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (url != null && url.startsWith("http://127.0.0.1:")) {
                    pageLoaded = true;
                    runOnUiThread(() -> {
                        if (loadingBanner != null) {
                            loadingBanner.setVisibility(ViewGroup.GONE);
                        }
                    });
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                String failingUrl = (request != null && request.getUrl() != null)
                        ? request.getUrl().toString()
                        : "";
                if (handleExternalUrl(failingUrl)) {
                    return;
                }
                if (!pageLoaded && failingUrl.startsWith("http://127.0.0.1:")) {
                    view.postDelayed(() -> {
                        if (!pageLoaded && !isFinishing() && !isDestroyed()) {
                            view.loadUrl("http://127.0.0.1:" + activeServerPort + "/");
                        }
                    }, 500);
                    return;
                }
                super.onReceivedError(view, request, error);
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                if (resultMsg == null) {
                    return false;
                }
                WebView.HitTestResult hit = view.getHitTestResult();
                String extra = (hit != null) ? hit.getExtra() : null;
                if (extra != null && handleExternalUrl(extra)) {
                    return false;
                }
                WebView tempView = new WebView(view.getContext());
                tempView.getSettings().setJavaScriptEnabled(true);
                tempView.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                        String u = (req != null && req.getUrl() != null) ? req.getUrl().toString() : "";
                        return handleExternalUrl(u);
                    }

                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v, String u) {
                        return handleExternalUrl(u);
                    }
                });
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(tempView);
                resultMsg.sendToTarget();
                return true;
            }
        });
        container.addView(webView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        setContentView(container);
        startPythonServer(loadingBanner);
    }

    private void invokePythonStartServer(Python py) {
        new Thread(() -> {
            try {
                PyObject serverMod = py.getModule("pos_server");
                serverMod.callAttr("start_server");
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, "ChowdownHttpServer").start();
    }

    private void startPythonServer(TextView banner) {
        if (!serverBootInProgress.compareAndSet(false, true)) {
            return;
        }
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

                int healthyPort = findHealthyServerPort();
                if (healthyPort == -1) {
                    invokePythonStartServer(py);
                }

                int attempts = 0;
                while (!isFinishing() && !isDestroyed()) {
                    healthyPort = findHealthyServerPort();
                    if (healthyPort != -1) {
                        activeServerPort = healthyPort;
                        final String targetUrl = "http://127.0.0.1:" + healthyPort + "/";
                        runOnUiThread(() -> {
                            if (!isFinishing() && !isDestroyed() && webView != null) {
                                webView.loadUrl(targetUrl);
                            }
                        });
                        return;
                    }
                    attempts++;
                    if (attempts % 12 == 0) {
                        runOnUiThread(() -> {
                            if (banner != null) {
                                banner.setText("Starting Chowdown POS... (Tap to Retry)");
                            }
                        });
                        invokePythonStartServer(py);
                    }
                    Thread.sleep(250);
                }
            } catch (Exception e) {
                e.printStackTrace();
                runOnUiThread(() -> {
                    if (banner != null) {
                        banner.setText("Error starting POS server: " + e.getMessage());
                    }
                });
            } finally {
                serverBootInProgress.set(false);
            }
        }, "ChowdownPyInit").start();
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
