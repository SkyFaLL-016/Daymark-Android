package dev.runsat.daymark;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.util.concurrent.TimeUnit;

public final class DaymarkSyncWorker extends Worker {
    private static final Constraints CONNECTED = new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();

    public DaymarkSyncWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    static void schedule(Context context) {
        WorkManager manager = WorkManager.getInstance(context);
        manager.enqueueUniqueWork("daymark-sync", ExistingWorkPolicy.KEEP,
            new OneTimeWorkRequest.Builder(DaymarkSyncWorker.class).setConstraints(CONNECTED)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS).build());
    }

    static void start(Context context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("daymark-sync-reconcile", ExistingPeriodicWorkPolicy.KEEP,
            new PeriodicWorkRequest.Builder(DaymarkSyncWorker.class, 15, TimeUnit.MINUTES).setConstraints(CONNECTED).build());
        schedule(context);
    }

    @NonNull
    @Override
    public Result doWork() {
        try {
            OfflineStore store = OfflineStore.get(getApplicationContext());
            return new SyncCoordinator(store).run(getRunAttemptCount()) ? Result.success() : Result.retry();
        } catch (Exception fault) {
            return Result.failure();
        }
    }
}
