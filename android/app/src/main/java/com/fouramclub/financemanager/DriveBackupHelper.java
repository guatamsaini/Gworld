package com.fouramclub.financemanager;

import android.accounts.Account;
import android.content.Context;
import android.content.SharedPreferences;
import com.google.android.gms.auth.GoogleAuthException;
import com.google.android.gms.auth.GoogleAuthUtil;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;

public final class DriveBackupHelper {

    public static final String DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file";
    public static final String OAUTH_SCOPE = "oauth2:" + DRIVE_FILE_SCOPE;
    public static final String PREFS_NAME = "GworldDriveBackupPrefs";
    public static final String KEY_ACCOUNT_EMAIL = "drive_account_email";
    public static final String KEY_DISPLAY_NAME = "drive_display_name";
    public static final String KEY_STATE_JSON = "latest_state_json";
    public static final String KEY_AUTO_BACKUP = "auto_backup_enabled";
    public static final String KEY_LAST_BACKUP_LABEL = "last_backup_label";
    public static final String KEY_LAST_BACKUP_ERROR = "last_backup_error";

    private static final String FOLDER_NAME = "4Am Club";
    private static final String BACKUP_FILE_NAME = "gworld-backup.json";

    private DriveBackupHelper() {}

    public static SharedPreferences getPrefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static String getAccessToken(Context context, String email) throws IOException, GoogleAuthException {
        Account account = new Account(email, "com.google");
        return GoogleAuthUtil.getToken(context.getApplicationContext(), account, OAUTH_SCOPE);
    }

    public static DriveUserInfo fetchDriveUserInfo(String accessToken) throws Exception {
        String response = httpGet("https://www.googleapis.com/drive/v3/about?fields=user(displayName,emailAddress)", accessToken);
        JSONObject root = new JSONObject(response);
        JSONObject user = root.optJSONObject("user");
        if (user == null) {
            return new DriveUserInfo("", "");
        }
        return new DriveUserInfo(user.optString("displayName", ""), user.optString("emailAddress", ""));
    }

    public static String findOrCreateGworldFolder(String accessToken) throws Exception {
        String q = "mimeType='application/vnd.google-apps.folder' and name='" + FOLDER_NAME + "' and trashed=false";
        String searchUrl =
            "https://www.googleapis.com/drive/v3/files?spaces=drive&fields=files(id,name)&q=" +
            URLEncoder.encode(q, "UTF-8");
        String searchResp = httpGet(searchUrl, accessToken);
        JSONObject searchJson = new JSONObject(searchResp);
        JSONArray files = searchJson.optJSONArray("files");
        if (files != null && files.length() > 0) {
            return files.getJSONObject(0).getString("id");
        }

        JSONObject folderMeta = new JSONObject();
        folderMeta.put("name", FOLDER_NAME);
        folderMeta.put("mimeType", "application/vnd.google-apps.folder");

        String createResp = httpJsonRequest(
            "POST",
            "https://www.googleapis.com/drive/v3/files?fields=id",
            accessToken,
            folderMeta.toString()
        );
        JSONObject created = new JSONObject(createResp);
        return created.getString("id");
    }

    public static void uploadBackupToGworldFolder(String accessToken, String jsonPayload) throws Exception {
        String folderId = findOrCreateGworldFolder(accessToken);

        String q = "'" + folderId + "' in parents and name='" + BACKUP_FILE_NAME + "' and trashed=false";
        String searchUrl =
            "https://www.googleapis.com/drive/v3/files?spaces=drive&fields=files(id,name)&q=" +
            URLEncoder.encode(q, "UTF-8");
        String searchResp = httpGet(searchUrl, accessToken);
        JSONObject searchJson = new JSONObject(searchResp);
        JSONArray files = searchJson.optJSONArray("files");

        String existingFileId = (files != null && files.length() > 0) ? files.getJSONObject(0).getString("id") : null;

        JSONObject metadata = new JSONObject();
        metadata.put("name", BACKUP_FILE_NAME);
        if (existingFileId == null) {
            JSONArray parents = new JSONArray();
            parents.put(folderId);
            metadata.put("parents", parents);
        }

        String boundary = "gworld_boundary_" + System.currentTimeMillis();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writeUtf8(body, "--" + boundary + "\r\n");
        writeUtf8(body, "Content-Type: application/json; charset=UTF-8\r\n\r\n");
        writeUtf8(body, metadata.toString() + "\r\n");
        writeUtf8(body, "--" + boundary + "\r\n");
        writeUtf8(body, "Content-Type: application/json; charset=UTF-8\r\n\r\n");
        writeUtf8(body, jsonPayload + "\r\n");
        writeUtf8(body, "--" + boundary + "--\r\n");

        String uploadUrl = existingFileId == null
            ? "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id,modifiedTime"
            : "https://www.googleapis.com/upload/drive/v3/files/" + existingFileId + "?uploadType=multipart&fields=id,modifiedTime";
        String method = existingFileId == null ? "POST" : "PATCH";

        HttpURLConnection conn = (HttpURLConnection) new URL(uploadUrl).openConnection();
        conn.setRequestMethod(method);
        conn.setDoOutput(true);
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("Authorization", "Bearer " + accessToken);
        conn.setRequestProperty("Content-Type", "multipart/related; boundary=" + boundary);

        byte[] bytes = body.toByteArray();
        try (OutputStream os = conn.getOutputStream()) {
            os.write(bytes);
            os.flush();
        }

        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            String err = readStream(conn.getErrorStream());
            throw new IOException("Drive upload failed (" + code + "): " + err);
        }
    }

    public static String downloadBackupFromGworldFolder(String accessToken) throws Exception {
        String folderId = findOrCreateGworldFolder(accessToken);
        String q = "'" + folderId + "' in parents and name='" + BACKUP_FILE_NAME + "' and trashed=false";
        String searchUrl =
            "https://www.googleapis.com/drive/v3/files?spaces=drive&fields=files(id,name)&q=" +
            URLEncoder.encode(q, "UTF-8");
        String searchResp = httpGet(searchUrl, accessToken);
        JSONObject searchJson = new JSONObject(searchResp);
        JSONArray files = searchJson.optJSONArray("files");
        if (files == null || files.length() == 0) {
            return null;
        }
        String fileId = files.getJSONObject(0).getString("id");
        return httpGet("https://www.googleapis.com/drive/v3/files/" + fileId + "?alt=media", accessToken);
    }

    private static String httpGet(String urlStr, String accessToken) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("Authorization", "Bearer " + accessToken);
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            throw new IOException("Drive GET failed (" + code + "): " + readStream(conn.getErrorStream()));
        }
        return readStream(conn.getInputStream());
    }

    private static String httpJsonRequest(String method, String urlStr, String accessToken, String jsonBody) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        conn.setDoOutput(true);
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("Authorization", "Bearer " + accessToken);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        try (OutputStream os = conn.getOutputStream()) {
            os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            os.flush();
        }
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            throw new IOException("Drive " + method + " failed (" + code + "): " + readStream(conn.getErrorStream()));
        }
        return readStream(conn.getInputStream());
    }

    private static void writeUtf8(ByteArrayOutputStream out, String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String readStream(InputStream is) throws IOException {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line);
            }
        }
        return sb.toString();
    }

    public static final class DriveUserInfo {
        public final String displayName;
        public final String emailAddress;

        public DriveUserInfo(String displayName, String emailAddress) {
            this.displayName = displayName;
            this.emailAddress = emailAddress;
        }
    }
}
