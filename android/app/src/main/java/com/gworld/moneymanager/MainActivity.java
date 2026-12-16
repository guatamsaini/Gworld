package com.gworld.moneymanager;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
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
import com.getcapacitor.BridgeActivity;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

public class MainActivity extends BridgeActivity {

    private static final int LIGHT_BG = Color.parseColor("#f7f5fb");
    private static final int DARK_BG = Color.parseColor("#0e0d12");

    private OnBackPressedCallback webBackCallback;
    private View rootContainer;
    private ActivityResultLauncher<Intent> exportDocumentLauncher;
    private ActivityResultLauncher<Intent> shareBackupLauncher;
    private String pendingExportJson;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window window = getWindow();
        WindowCompat.setDecorFitsSystemWindows(window, false);

        exportDocumentLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                String jsonToWrite = pendingExportJson;
                pendingExportJson = null;

                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null && result.getData().getData() != null && jsonToWrite != null) {
                    Uri uri = result.getData().getData();
                    try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                        if (os != null) {
                            os.write(jsonToWrite.getBytes(StandardCharsets.UTF_8));
                            os.flush();
                            notifyBackupCallback(true, "Backup saved successfully!");
                            return;
                        }
                    } catch (Exception e) {
                        notifyBackupCallback(false, "Failed to save backup file");
                        return;
                    }
                }
                notifyBackupCallback(false, "Backup save cancelled");
            }
        );

        shareBackupLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> notifyBackupCallback(true, "Backup shared! Check your Drive/target app.")
        );

        boolean initialDark =
            (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;

        WebView webView = getBridge() != null ? getBridge().getWebView() : null;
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

            webView.addJavascriptInterface(new GworldNativeBridge(), "GworldNative");
        }

        applySystemBarAppearance(initialDark);

        webBackCallback = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                WebView currentWebView = getBridge() != null ? getBridge().getWebView() : null;
                if (currentWebView != null) {
                    currentWebView.evaluateJavascript("window.__gworldHandleBack && window.__gworldHandleBack()", null);
                }
            }
        };
        getOnBackPressedDispatcher().addCallback(this, webBackCallback);
    }

    private void notifyBackupCallback(boolean success, String message) {
        WebView currentWebView = getBridge() != null ? getBridge().getWebView() : null;
        if (currentWebView != null) {
            String js = "window.__gworldOnBackupResult && window.__gworldOnBackupResult(" + success + ", " + JSONObject.quote(message) + ")";
            currentWebView.post(() -> currentWebView.evaluateJavascript(js, null));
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
        if (controller != null) {
            controller.setAppearanceLightStatusBars(!isDark);
            controller.setAppearanceLightNavigationBars(!isDark);
        }

        WebView webView = getBridge() != null ? getBridge().getWebView() : null;
        if (webView != null) {
            webView.setBackgroundColor(bgColor);
        }
    }

    private class GworldNativeBridge {

        @JavascriptInterface
        public void setCanGoBack(boolean canGoBack) {
            runOnUiThread(() -> {
                if (webBackCallback != null) {
                    webBackCallback.setEnabled(canGoBack);
                }
            });
        }

        @JavascriptInterface
        public void setTheme(boolean isDark) {
            runOnUiThread(() -> applySystemBarAppearance(isDark));
        }

        @JavascriptInterface
        public void shareBackup(String fileName, String jsonContent) {
            runOnUiThread(() -> {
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
                    sendIntent.putExtra(Intent.EXTRA_SUBJECT, "Gworld Finance Backup");
                    sendIntent.putExtra(Intent.EXTRA_TEXT, "Private Gworld Personal & Business Finance Backup");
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
            runOnUiThread(() -> {
                String safeName = sanitizeFileName(fileName);
                pendingExportJson = jsonContent != null ? jsonContent : "{}";
                try {
                    Intent createIntent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    createIntent.addCategory(Intent.CATEGORY_OPENABLE);
                    createIntent.setType("application/json");
                    createIntent.putExtra(Intent.EXTRA_TITLE, safeName);
                    exportDocumentLauncher.launch(createIntent);
                } catch (Exception e) {
                    pendingExportJson = null;
                    notifyBackupCallback(false, "Unable to open file saver");
                }
            });
        }
    }
}
