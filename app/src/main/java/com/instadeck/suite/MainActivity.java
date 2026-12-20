package com.instadeck.suite;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.auth.api.identity.RevokeAccessRequest;
import com.google.android.gms.common.api.Scope;
import com.google.android.gms.common.api.ApiException;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int REQUEST_AUTHORIZATION = 7401;
    private static final String DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file";
    private WebView webView;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private String pendingBackupJson;
    private String pendingDriveOperation;
    private boolean driveBusy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        webView.addJavascriptInterface(new BiometricBridge(), "AndroidBiometric");
        webView.addJavascriptInterface(new DriveBridge(), "AndroidDrive");
        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient());
        webView.loadUrl("file:///android_asset/index.html");
        setContentView(webView);
    }

    private void authorize(String operation, String json) {
        if (driveBusy) {
            String busyMessage = "A Google Drive request is already in progress. Please wait.";
            String callback = "restore".equals(operation)
                    ? "window.onDriveRestoreResult(false," + JSONObject.quote(busyMessage) + ");"
                    : "window.onDriveBackupResult(false," + JSONObject.quote(busyMessage) + ");";
            if (webView != null) webView.evaluateJavascript(callback, null);
            return;
        }
        driveBusy = true;
        pendingDriveOperation = operation;
        pendingBackupJson = json;
        AuthorizationRequest request = AuthorizationRequest.builder()
                .setRequestedScopes(Collections.singletonList(new Scope(DRIVE_FILE_SCOPE)))
                .build();
        Identity.getAuthorizationClient(this).authorize(request)
                .addOnSuccessListener(result -> handleAuthorizationResult(result))
                .addOnFailureListener(error -> driveCallback(false, errorMessage(error)));
    }

    private void handleAuthorizationResult(AuthorizationResult result) {
        if (result.hasResolution()) {
            PendingIntent pendingIntent = result.getPendingIntent();
            try {
                startIntentSenderForResult(pendingIntent.getIntentSender(), REQUEST_AUTHORIZATION,
                        null, 0, 0, 0);
            } catch (Exception error) {
                driveCallback(false, "Could not start Google authorization: " + errorMessage(error));
            }
            return;
        }
        String token = result.getAccessToken();
        if (token == null || token.isEmpty()) {
            driveCallback(false, "Google did not return a Drive access token. Please retry.");
            return;
        }
        final String operation = pendingDriveOperation;
        final String json = pendingBackupJson;
        io.execute(() -> {
            try {
                if ("backup".equals(operation)) {
                    String fileName = "instadeck_backup_" +
                            new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".json";
                    String resultJson = uploadBackup(token, json, fileName);
                    JSONObject response = new JSONObject(resultJson);
                    driveCallback(true, "Backup uploaded to Google Drive: " + response.optString("name", fileName));
                } else if ("restore".equals(operation)) {
                    String backup = downloadLatestBackup(token);
                    if (backup == null) {
                        driveCallback(false, "No InstaDeck backup was found in Google Drive.");
                    } else {
                        restoreCallback(true, backup);
                    }
                }
            } catch (Exception error) {
                driveCallback(false, errorMessage(error));
            }
        });
    }

    private String uploadBackup(String token, String json, String fileName) throws Exception {
        String boundary = "instadeck_" + System.currentTimeMillis();
        URL url = new URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id,name,modifiedTime");
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestMethod("POST");
        connection.setConnectTimeout(30000);
        connection.setReadTimeout(30000);
        connection.setRequestProperty("Authorization", "Bearer " + token);
        connection.setRequestProperty("Content-Type", "multipart/related; boundary=" + boundary);
        connection.setDoOutput(true);
        JSONObject metadata = new JSONObject();
        metadata.put("name", fileName);
        metadata.put("mimeType", "application/json");
        try (OutputStream out = connection.getOutputStream()) {
            writeUtf8(out, "--" + boundary + "\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n");
            writeUtf8(out, metadata.toString());
            writeUtf8(out, "\r\n--" + boundary + "\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n");
            writeUtf8(out, json);
            writeUtf8(out, "\r\n--" + boundary + "--");
        }
        return readResponse(connection);
    }

    private String downloadLatestBackup(String token) throws Exception {
        String query = "mimeType='application/json' and name contains 'instadeck_backup' and trashed=false";
        String encoded = java.net.URLEncoder.encode(query, "UTF-8");
        URL listUrl = new URL("https://www.googleapis.com/drive/v3/files?q=" + encoded +
                "&orderBy=modifiedTime%20desc&pageSize=1&fields=files(id,name)");
        HttpURLConnection listConnection = (HttpURLConnection) listUrl.openConnection();
        listConnection.setConnectTimeout(30000);
        listConnection.setReadTimeout(30000);
        listConnection.setRequestProperty("Authorization", "Bearer " + token);
        JSONObject listing = new JSONObject(readResponse(listConnection));
        JSONArray files = listing.optJSONArray("files");
        if (files == null || files.length() == 0) return null;
        String id = files.getJSONObject(0).getString("id");
        URL fileUrl = new URL("https://www.googleapis.com/drive/v3/files/" +
                java.net.URLEncoder.encode(id, "UTF-8") + "?alt=media");
        HttpURLConnection fileConnection = (HttpURLConnection) fileUrl.openConnection();
        fileConnection.setConnectTimeout(30000);
        fileConnection.setReadTimeout(30000);
        fileConnection.setRequestProperty("Authorization", "Bearer " + token);
        return readResponse(fileConnection);
    }

    private static void writeUtf8(OutputStream out, String value) throws Exception {
        out.write(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String readResponse(HttpURLConnection connection) throws Exception {
        int status = connection.getResponseCode();
        InputStream stream = status >= 200 && status < 300 ? connection.getInputStream() : connection.getErrorStream();
        StringBuilder body = new StringBuilder();
        if (stream != null) {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) body.append(line);
            }
        }
        connection.disconnect();
        if (status < 200 || status >= 300) throw new Exception("Google Drive API error (" + status + "): " + body);
        return body.toString();
    }

    private String errorMessage(Exception error) {
        String message = error.getMessage();
        return message == null || message.trim().isEmpty() ? "Google Drive operation failed." : message;
    }

    private void driveCallback(boolean success, String message) {
        runOnUiThread(() -> {
            if (webView == null) return;
            String callback = "restore".equals(pendingDriveOperation)
                    ? "window.onDriveRestoreResult(" + success + "," + JSONObject.quote(message) + ");"
                    : "window.onDriveBackupResult(" + success + "," + JSONObject.quote(message) + ");";
            webView.evaluateJavascript(callback, null);
            driveBusy = false;
            pendingDriveOperation = null;
            pendingBackupJson = null;
        });
    }

    private void restoreCallback(boolean success, String json) {
        runOnUiThread(() -> {
            if (webView == null) return;
            String js = "window.onDriveRestoreResult(" + success + "," + JSONObject.quote(json) + ");";
            webView.evaluateJavascript(js, null);
            driveBusy = false;
            pendingDriveOperation = null;
            pendingBackupJson = null;
        });
    }

    public class DriveBridge {
        @JavascriptInterface
        public void backup(String json) {
            runOnUiThread(() -> authorize("backup", json));
        }

        @JavascriptInterface
        public void restoreLatestBackup() {
            runOnUiThread(() -> authorize("restore", null));
        }
    }

    public class BiometricBridge {
        @JavascriptInterface
        public void authenticate() {
            runOnUiThread(() -> {
                BiometricPrompt prompt = new BiometricPrompt.Builder(MainActivity.this)
                        .setTitle("InstaDeck Biometric Lock")
                        .setSubtitle("Authenticate with fingerprint or face unlock")
                        .setNegativeButton("Use Custom Password", getMainExecutor(), (dialog, which) ->
                                notifyWebView(false, "Switched to custom password"))
                        .build();
                prompt.authenticate(new CancellationSignal(), getMainExecutor(),
                        new BiometricPrompt.AuthenticationCallback() {
                            @Override
                            public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                                notifyWebView(true, "Authenticated");
                            }
                            @Override
                            public void onAuthenticationError(int code, CharSequence message) {
                                notifyWebView(false, message == null ? "Biometric error" : message.toString());
                            }
                            @Override
                            public void onAuthenticationFailed() {
                                notifyWebView(false, "Biometric not recognized");
                            }
                        });
            });
        }
    }

    private void notifyWebView(boolean success, String message) {
        if (webView == null) return;
        webView.post(() -> webView.evaluateJavascript("window.onAndroidBiometricResult(" + success + "," +
                JSONObject.quote(message) + ");", null));
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_AUTHORIZATION) {
            if (resultCode != RESULT_OK || data == null) {
                driveCallback(false, "Google Drive permission was cancelled.");
                return;
            }
            try {
                AuthorizationResult result = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data);
                handleAuthorizationResult(result);
            } catch (ApiException error) {
                driveCallback(false, "Google authorization failed: " + errorMessage(error));
            }
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.removeJavascriptInterface("AndroidBiometric");
            webView.removeJavascriptInterface("AndroidDrive");
            webView.destroy();
            webView = null;
        }
        io.shutdown();
        super.onDestroy();
    }
}
