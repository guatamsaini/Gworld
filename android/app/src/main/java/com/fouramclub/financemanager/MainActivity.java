package com.fouramclub.financemanager;

import android.accounts.AccountManager;
import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebView;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import com.getcapacitor.Bridge;
import com.getcapacitor.BridgeActivity;
import com.getcapacitor.WebViewListener;
import com.google.android.gms.auth.UserRecoverableAuthException;
import com.google.android.gms.common.AccountPicker;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

public class MainActivity extends BridgeActivity {

    private static final int LIGHT_BG = Color.parseColor("#f7f5fb");
    private static final int DARK_BG = Color.parseColor("#0e0d12");

    private static long lastRendererRecoveryMs = 0L;

    private final ExecutorService driveExecutor = Executors.newSingleThreadExecutor();

    private OnBackPressedCallback webBackCallback;
    private View rootContainer;
    private ActivityResultLauncher<Intent> exportDocumentLauncher;
    private ActivityResultLauncher<Intent> shareBackupLauncher;
    private ActivityResultLauncher<Intent> accountPickerLauncher;
    private ActivityResultLauncher<Intent> driveConsentLauncher;

    private byte[] pendingExportBytes;
    private String pendingDriveEmail;
    private boolean lastKnownDark;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window window = getWindow();
        WindowCompat.setDecorFitsSystemWindows(window, false);

        exportDocumentLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                byte[] bytesToWrite = pendingExportBytes;
                pendingExportBytes = null;

                if (
                    result.getResultCode() == Activity.RESULT_OK
                        && result.getData() != null
                        && result.getData().getData() != null
                        && bytesToWrite != null
                ) {
                    Uri uri = result.getData().getData();
                    try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                        if (os != null) {
                            os.write(bytesToWrite);
                            os.flush();
                            notifyBackupCallback(true, "File saved successfully!");
                            return;
                        }
                    } catch (Exception e) {
                        notifyBackupCallback(false, "Failed to save file");
                        return;
                    }
                }
                notifyBackupCallback(false, "File save cancelled");
            }
        );

        shareBackupLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> notifyBackupCallback(true, "Backup shared! Check your Drive/target app.")
        );

        accountPickerLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                    String accountName = result.getData().getStringExtra(AccountManager.KEY_ACCOUNT_NAME);
                    if (accountName != null && !accountName.isEmpty()) {
                        pendingDriveEmail = accountName;
                        authorizeAndSyncDriveAccount(accountName);
                        return;
                    }
                }
                notifyDriveToast(false, "Google account selection cancelled");
            }
        );

        driveConsentLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == Activity.RESULT_OK && pendingDriveEmail != null && !pendingDriveEmail.isEmpty()) {
                    authorizeAndSyncDriveAccount(pendingDriveEmail);
                } else {
                    notifyDriveToast(false, "Google Drive permission was not granted");
                }
            }
        );

        lastKnownDark =
            (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;

        Bridge activeBridge = getBridge();
        WebView webView = activeBridge != null ? activeBridge.getWebView() : null;
        if (webView != null) {
            if (webView.getParent() instanceof View) {
                rootContainer = (View) webView.getParent();
            } else {
                rootContainer = webView;
            }

            ViewCompat.setOnApplyWindowInsetsListener(rootContainer, (v, windowInsets) -> {
                Insets bars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                        | WindowInsetsCompat.Type.displayCutout()
                        | WindowInsetsCompat.Type.ime()
                );
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return WindowInsetsCompat.CONSUMED;
            });
            ViewCompat.requestApplyInsets(rootContainer);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
                } catch (Exception ignored) {}
            }

            webView.addJavascriptInterface(new GworldNativeBridge(), "GworldNative");
        }

        if (activeBridge != null) {
            activeBridge.addWebViewListener(new WebViewListener() {
                @Override
                public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                    if (view != null && view.getParent() instanceof ViewGroup) {
                        try {
                            ((ViewGroup) view.getParent()).removeView(view);
                        } catch (Exception ignored) {}
                    }
                    if (!isFinishing() && !isDestroyed()) {
                        long now = SystemClock.elapsedRealtime();
                        if (now - lastRendererRecoveryMs > 2000L) {
                            lastRendererRecoveryMs = now;
                            runOnUiThread(() -> {
                                if (!isFinishing() && !isDestroyed()) {
                                    recreate();
                                }
                            });
                        }
                    }
                    return true;
                }
            });
        }

        applySystemBarAppearance(lastKnownDark);

        webBackCallback = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                WebView currentWebView = getWebViewSafe();
                if (currentWebView != null) {
                    evaluateJsSafe(currentWebView, "window.__gworldHandleBack && window.__gworldHandleBack()");
                }
            }
        };
        getOnBackPressedDispatcher().addCallback(this, webBackCallback);

        try {
            SharedPreferences prefs = DriveBackupHelper.getPrefs(this);
            if (prefs.getBoolean(DriveBackupHelper.KEY_AUTO_BACKUP, false)
                && !prefs.getString(DriveBackupHelper.KEY_ACCOUNT_EMAIL, "").isEmpty()) {
                DriveBackupWorker.scheduleNextNightlyBackup(this);
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onResume() {
        super.onResume();
        if (rootContainer != null) {
            ViewCompat.requestApplyInsets(rootContainer);
        }
        boolean isDark =
            (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (isDark != lastKnownDark) {
            lastKnownDark = isDark;
            applySystemBarAppearance(isDark);
            WebView currentWebView = getWebViewSafe();
            if (currentWebView != null) {
                evaluateJsSafe(currentWebView, "window.__gworldOnSystemThemeChange && window.__gworldOnSystemThemeChange(" + isDark + ")");
            }
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean isDark = (newConfig.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        lastKnownDark = isDark;
        applySystemBarAppearance(isDark);
        WebView currentWebView = getWebViewSafe();
        if (currentWebView != null) {
            evaluateJsSafe(currentWebView, "window.__gworldOnSystemThemeChange && window.__gworldOnSystemThemeChange(" + isDark + ")");
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        driveExecutor.shutdownNow();
    }

    private WebView getWebViewSafe() {
        if (isFinishing() || isDestroyed()) {
            return null;
        }
        Bridge b = getBridge();
        return b != null ? b.getWebView() : null;
    }

    private void evaluateJsSafe(WebView webView, String script) {
        if (webView == null || isFinishing() || isDestroyed()) {
            return;
        }
        webView.post(() -> {
            if (!isFinishing() && !isDestroyed()) {
                try {
                    webView.evaluateJavascript(script, null);
                } catch (Exception ignored) {}
            }
        });
    }

    private void authorizeAndSyncDriveAccount(String email) {
        if (driveExecutor.isShutdown() || isFinishing() || isDestroyed()) {
            return;
        }
        driveExecutor.execute(() -> {
            try {
                String token = DriveBackupHelper.getAccessToken(this, email);
                DriveBackupHelper.DriveUserInfo info = DriveBackupHelper.fetchDriveUserInfo(token);
                String displayName = (info.displayName != null && !info.displayName.isEmpty())
                    ? info.displayName
                    : email.split("@")[0];

                SharedPreferences prefs = DriveBackupHelper.getPrefs(this);
                boolean firstConnect = !prefs.contains(DriveBackupHelper.KEY_AUTO_BACKUP);
                SharedPreferences.Editor editor = prefs.edit()
                    .putString(DriveBackupHelper.KEY_ACCOUNT_EMAIL, email)
                    .putString(DriveBackupHelper.KEY_DISPLAY_NAME, displayName)
                    .putString(DriveBackupHelper.KEY_LAST_BACKUP_ERROR, "");
                if (firstConnect) {
                    editor.putBoolean(DriveBackupHelper.KEY_AUTO_BACKUP, true);
                }
                editor.apply();

                if (prefs.getBoolean(DriveBackupHelper.KEY_AUTO_BACKUP, true)) {
                    DriveBackupWorker.scheduleNextNightlyBackup(this);
                }

                String stateJson = prefs.getString(DriveBackupHelper.KEY_STATE_JSON, "");
                if (!stateJson.isEmpty()) {
                    DriveBackupHelper.uploadBackupToGworldFolder(token, stateJson);
                    String stamp = new SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(new Date());
                    prefs.edit()
                        .putString(DriveBackupHelper.KEY_LAST_BACKUP_LABEL, stamp)
                        .putString(DriveBackupHelper.KEY_LAST_BACKUP_ERROR, "")
                        .apply();
                }

                notifyDriveStatus();
                notifyDriveToast(true, "Connected as " + displayName + " (4Am Club folder ready)");
            } catch (UserRecoverableAuthException authEx) {
                Intent consentIntent = authEx.getIntent();
                if (consentIntent != null && !isFinishing() && !isDestroyed()) {
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            try {
                                driveConsentLauncher.launch(consentIntent);
                            } catch (Exception e) {
                                notifyDriveToast(false, "Unable to open Google authorization");
                            }
                        }
                    });
                } else {
                    notifyDriveToast(false, "Google Drive authorization needed");
                }
            } catch (Exception e) {
                String rawMsg = e.getMessage() != null ? e.getMessage() : "Google Drive sign-in failed";
                String msg = rawMsg.contains("UnregisteredOnApiConsole")
                    ? "Google Cloud setup required: enable Drive API and add an Android OAuth Client for com.fouramclub.financemanager (SHA-1: 01:08:C1:B9:41:81:95:B5:3F:1B:A5:94:33:62:C8:DA:17:65:25:E8)."
                    : rawMsg;
                DriveBackupHelper.getPrefs(this).edit()
                    .putString(DriveBackupHelper.KEY_LAST_BACKUP_ERROR, msg)
                    .apply();
                notifyDriveStatus();
                notifyDriveToast(false, "Drive sign-in error: " + msg);
            }
        });
    }

    private String buildDriveStatusJson() {
        SharedPreferences prefs = DriveBackupHelper.getPrefs(this);
        JSONObject obj = new JSONObject();
        try {
            obj.put("email", prefs.getString(DriveBackupHelper.KEY_ACCOUNT_EMAIL, ""));
            obj.put("displayName", prefs.getString(DriveBackupHelper.KEY_DISPLAY_NAME, ""));
            obj.put("autoBackup", prefs.getBoolean(DriveBackupHelper.KEY_AUTO_BACKUP, true));
            obj.put("lastBackupLabel", prefs.getString(DriveBackupHelper.KEY_LAST_BACKUP_LABEL, ""));
            obj.put("lastError", prefs.getString(DriveBackupHelper.KEY_LAST_BACKUP_ERROR, ""));
        } catch (Exception ignored) {}
        return obj.toString();
    }

    private void notifyDriveStatus() {
        WebView currentWebView = getWebViewSafe();
        if (currentWebView != null) {
            evaluateJsSafe(currentWebView, "window.__gworldOnDriveStatus && window.__gworldOnDriveStatus(" + buildDriveStatusJson() + ")");
        }
    }

    private void notifyDriveToast(boolean success, String message) {
        WebView currentWebView = getWebViewSafe();
        if (currentWebView != null) {
            evaluateJsSafe(currentWebView, "window.__gworldOnDriveToast && window.__gworldOnDriveToast(" + success + ", " + JSONObject.quote(message) + ")");
        }
    }

    private void notifyBackupCallback(boolean success, String message) {
        WebView currentWebView = getWebViewSafe();
        if (currentWebView != null) {
            evaluateJsSafe(currentWebView, "window.__gworldOnBackupResult && window.__gworldOnBackupResult(" + success + ", " + JSONObject.quote(message) + ")");
        }
    }

    private String sanitizeFileName(String fileName) {
        if (fileName == null || fileName.trim().isEmpty()) {
            return "gworld-backup.json";
        }
        String base = new File(fileName).getName().replaceAll("[^a-zA-Z0-9._-]", "_");
        return base.isEmpty() ? "gworld-backup.json" : base;
    }

    @SuppressWarnings("deprecation")
    private void applySystemBarAppearance(boolean isDark) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        int bgColor = isDark ? DARK_BG : LIGHT_BG;
        Window window = getWindow();

        if (rootContainer != null) {
            rootContainer.setBackgroundColor(bgColor);
        }
        window.getDecorView().setBackgroundColor(bgColor);

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            window.setStatusBarColor(bgColor);
            window.setNavigationBarColor(bgColor);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.setNavigationBarContrastEnforced(false);
        }

        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(window, window.getDecorView());
        controller.setAppearanceLightStatusBars(!isDark);
        controller.setAppearanceLightNavigationBars(!isDark);

        WebView webView = getWebViewSafe();
        if (webView != null) {
            webView.setBackgroundColor(bgColor);
        }
    }

    private class GworldNativeBridge {

        @JavascriptInterface
        public void setCanGoBack(boolean canGoBack) {
            runOnUiThread(() -> {
                if (webBackCallback != null && !isFinishing() && !isDestroyed()) {
                    webBackCallback.setEnabled(canGoBack);
                }
            });
        }

        @JavascriptInterface
        public void setTheme(boolean isDark) {
            runOnUiThread(() -> {
                lastKnownDark = isDark;
                applySystemBarAppearance(isDark);
            });
        }

        @JavascriptInterface
        public void syncStateSnapshot(String jsonContent) {
            if (jsonContent != null && !jsonContent.isEmpty()) {
                DriveBackupHelper.getPrefs(MainActivity.this)
                    .edit()
                    .putString(DriveBackupHelper.KEY_STATE_JSON, jsonContent)
                    .apply();
            }
        }

        @JavascriptInterface
        public String getDriveStatus() {
            return buildDriveStatusJson();
        }

        @JavascriptInterface
        public void signInDrive() {
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                try {
                    Intent pickerIntent = AccountPicker.newChooseAccountIntent(
                        new AccountPicker.AccountChooserOptions.Builder()
                            .setAllowableAccountsTypes(Collections.singletonList("com.google"))
                            .build()
                    );
                    accountPickerLauncher.launch(pickerIntent);
                } catch (Exception e) {
                    notifyDriveToast(false, "Unable to open Google account picker");
                }
            });
        }

        @JavascriptInterface
        public void signOutDrive() {
            DriveBackupHelper.getPrefs(MainActivity.this)
                .edit()
                .remove(DriveBackupHelper.KEY_ACCOUNT_EMAIL)
                .remove(DriveBackupHelper.KEY_DISPLAY_NAME)
                .remove(DriveBackupHelper.KEY_LAST_BACKUP_ERROR)
                .apply();
            try {
                DriveBackupWorker.cancelNightlyBackup(MainActivity.this);
            } catch (Exception ignored) {}
            notifyDriveStatus();
            notifyDriveToast(true, "Disconnected Google Drive backup");
        }

        @JavascriptInterface
        public void setAutoBackupEnabled(boolean enabled) {
            DriveBackupHelper.getPrefs(MainActivity.this)
                .edit()
                .putBoolean(DriveBackupHelper.KEY_AUTO_BACKUP, enabled)
                .apply();
            try {
                if (enabled) {
                    DriveBackupWorker.scheduleNextNightlyBackup(MainActivity.this);
                    notifyDriveToast(true, "Auto-backup scheduled nightly at 1:00 AM");
                } else {
                    DriveBackupWorker.cancelNightlyBackup(MainActivity.this);
                    notifyDriveToast(true, "Nightly auto-backup paused");
                }
            } catch (Exception ignored) {}
            notifyDriveStatus();
        }

        @JavascriptInterface
        public void backupNowToDrive(String jsonContent) {
            if (jsonContent != null && !jsonContent.isEmpty()) {
                DriveBackupHelper.getPrefs(MainActivity.this)
                    .edit()
                    .putString(DriveBackupHelper.KEY_STATE_JSON, jsonContent)
                    .apply();
            }
            String email = DriveBackupHelper.getPrefs(MainActivity.this).getString(DriveBackupHelper.KEY_ACCOUNT_EMAIL, "");
            if (email.isEmpty()) {
                signInDrive();
                return;
            }
            pendingDriveEmail = email;
            authorizeAndSyncDriveAccount(email);
        }

        @JavascriptInterface
        public void restoreFromDrive() {
            String email = DriveBackupHelper.getPrefs(MainActivity.this).getString(DriveBackupHelper.KEY_ACCOUNT_EMAIL, "");
            if (email.isEmpty()) {
                notifyDriveToast(false, "Sign in to Google Drive first");
                return;
            }
            if (driveExecutor.isShutdown() || isFinishing() || isDestroyed()) {
                return;
            }
            pendingDriveEmail = email;
            driveExecutor.execute(() -> {
                try {
                    String token = DriveBackupHelper.getAccessToken(MainActivity.this, email);
                    String backupJson = DriveBackupHelper.downloadBackupFromGworldFolder(token);
                    if (backupJson == null || backupJson.isEmpty()) {
                        notifyDriveToast(false, "No backup found in Google Drive 4Am Club folder");
                        return;
                    }
                    WebView currentWebView = getWebViewSafe();
                    if (currentWebView != null) {
                        evaluateJsSafe(currentWebView, "window.__gworldOnDriveRestore && window.__gworldOnDriveRestore(" + JSONObject.quote(backupJson) + ")");
                    }
                } catch (UserRecoverableAuthException authEx) {
                    Intent consentIntent = authEx.getIntent();
                    if (consentIntent != null && !isFinishing() && !isDestroyed()) {
                        runOnUiThread(() -> {
                            if (!isFinishing() && !isDestroyed()) {
                                try {
                                    driveConsentLauncher.launch(consentIntent);
                                } catch (Exception e) {
                                    notifyDriveToast(false, "Unable to open Google authorization");
                                }
                            }
                        });
                    }
                } catch (Exception e) {
                    notifyDriveToast(false, "Restore failed: " + e.getMessage());
                }
            });
        }

        @JavascriptInterface
        public void shareBackup(String fileName, String jsonContent) {
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                String safeName = sanitizeFileName(fileName);
                try {
                    File outFile = new File(getCacheDir(), safeName);
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        fos.write((jsonContent != null ? jsonContent : "{}").getBytes(StandardCharsets.UTF_8));
                        fos.flush();
                    }

                    Uri contentUri = FileProvider.getUriForFile(
                        MainActivity.this,
                        getPackageName() + ".fileprovider",
                        outFile
                    );

                    Intent sendIntent = new Intent(Intent.ACTION_SEND);
                    sendIntent.setType("application/json");
                    sendIntent.putExtra(Intent.EXTRA_STREAM, contentUri);
                    sendIntent.putExtra(Intent.EXTRA_SUBJECT, "4Am Club Finance Backup");
                    sendIntent.putExtra(Intent.EXTRA_TEXT, "Private 4Am Club Finance Backup");
                    sendIntent.setClipData(ClipData.newUri(getContentResolver(), safeName, contentUri));
                    sendIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

                    Intent chooser = Intent.createChooser(sendIntent, "Save / Share Backup to Google Drive");
                    shareBackupLauncher.launch(chooser);
                } catch (Exception e) {
                    notifyBackupCallback(false, "Unable to open share sheet");
                }
            });
        }

        @JavascriptInterface
        public void exportBackup(String fileName, String jsonContent) {
            String safeName = sanitizeFileName(fileName);
            byte[] bytes = (jsonContent != null ? jsonContent : "{}").getBytes(StandardCharsets.UTF_8);
            launchSaveDocument(safeName, "application/json", bytes);
        }

        @JavascriptInterface
        public void exportBinaryFile(String fileName, String mimeType, String base64Content) {
            String safeName = sanitizeFileName(fileName);
            try {
                byte[] bytes = Base64.decode(base64Content != null ? base64Content : "", Base64.DEFAULT);
                String safeMime = (mimeType != null && !mimeType.isEmpty()) ? mimeType : "application/octet-stream";
                launchSaveDocument(safeName, safeMime, bytes);
            } catch (Exception e) {
                notifyBackupCallback(false, "Unable to prepare export file");
            }
        }

        private void launchSaveDocument(String safeName, String mimeType, byte[] bytes) {
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                pendingExportBytes = bytes;
                try {
                    Intent createIntent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    createIntent.addCategory(Intent.CATEGORY_OPENABLE);
                    createIntent.setType(mimeType);
                    createIntent.putExtra(Intent.EXTRA_TITLE, safeName);
                    exportDocumentLauncher.launch(createIntent);
                } catch (Exception e) {
                    pendingExportBytes = null;
                    notifyBackupCallback(false, "Unable to open file saver");
                }
            });
        }
    }
}
