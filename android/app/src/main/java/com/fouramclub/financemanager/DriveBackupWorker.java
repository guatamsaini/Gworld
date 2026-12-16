package com.fouramclub.financemanager;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import com.google.android.gms.auth.UserRecoverableAuthException;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

public class DriveBackupWorker extends Worker {

    private static final String UNIQUE_WORK_NAME = "gworld_nightly_1am_drive_backup";

    public DriveBackupWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context ctx = getApplicationContext();
        SharedPreferences prefs = DriveBackupHelper.getPrefs(ctx);

        boolean autoEnabled = prefs.getBoolean(DriveBackupHelper.KEY_AUTO_BACKUP, false);
        String email = prefs.getString(DriveBackupHelper.KEY_ACCOUNT_EMAIL, "");
        String stateJson = prefs.getString(DriveBackupHelper.KEY_STATE_JSON, "");

        if (!autoEnabled || email.isEmpty()) {
            return Result.success();
        }

        try {
            if (!stateJson.isEmpty()) {
                String token = DriveBackupHelper.getAccessToken(ctx, email);
                DriveBackupHelper.uploadBackupToGworldFolder(token, stateJson);
                String stamp = new SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(new Date());
                prefs.edit()
                    .putString(DriveBackupHelper.KEY_LAST_BACKUP_LABEL, "Auto 1 AM (" + stamp + ")")
                    .putString(DriveBackupHelper.KEY_LAST_BACKUP_ERROR, "")
                    .apply();
            }
            scheduleNextNightlyBackup(ctx);
            return Result.success();
        } catch (UserRecoverableAuthException authEx) {
            prefs.edit()
                .putString(DriveBackupHelper.KEY_LAST_BACKUP_ERROR, "Please re-sign in to Google Drive in Settings")
                .apply();
            scheduleNextNightlyBackup(ctx);
            return Result.failure();
        } catch (Exception e) {
            prefs.edit()
                .putString(DriveBackupHelper.KEY_LAST_BACKUP_ERROR, "Nightly backup paused: " + e.getMessage())
                .apply();
            scheduleNextNightlyBackup(ctx);
            return Result.retry();
        }
    }

    public static void scheduleNextNightlyBackup(Context context) {
        Calendar now = Calendar.getInstance();
        Calendar nextRun = Calendar.getInstance();
        nextRun.set(Calendar.HOUR_OF_DAY, 1);
        nextRun.set(Calendar.MINUTE, 0);
        nextRun.set(Calendar.SECOND, 0);
        nextRun.set(Calendar.MILLISECOND, 0);
        if (!nextRun.after(now)) {
            nextRun.add(Calendar.DAY_OF_YEAR, 1);
        }

        long delayMs = Math.max(60_000L, nextRun.getTimeInMillis() - now.getTimeInMillis());

        Constraints constraints = new Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build();

        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(DriveBackupWorker.class)
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setConstraints(constraints)
            .build();

        WorkManager.getInstance(context.getApplicationContext())
            .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, request);
    }

    public static void cancelNightlyBackup(Context context) {
        WorkManager.getInstance(context.getApplicationContext()).cancelUniqueWork(UNIQUE_WORK_NAME);
    }
}
