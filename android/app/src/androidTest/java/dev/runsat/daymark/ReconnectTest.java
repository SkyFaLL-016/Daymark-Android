package dev.runsat.daymark;

import dev.runsat.daymark.InstrumentationAccess.MobileClient;
import dev.runsat.daymark.InstrumentationAccess.OfflineStore;
import dev.runsat.daymark.InstrumentationAccess.OfflineWorkspace;
import dev.runsat.daymark.InstrumentationAccess.SyncCoordinator;

import android.content.Context;
import android.net.ConnectivityManager;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.Settings;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.InputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

@RunWith(AndroidJUnit4.class)
public class ReconnectTest {
    interface Condition {
        boolean evaluate() throws Exception;
    }

    private static void waitFor(Condition condition, long millis, String message) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + millis;
        do {
            if (condition.evaluate()) return;
            Thread.sleep(250);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError(message);
    }

    private static void airplane(boolean enabled) throws Exception {
        String command = "cmd connectivity airplane-mode " + (enabled ? "enable" : "disable");
        ParcelFileDescriptor pipe = InstrumentationRegistry.getInstrumentation().getUiAutomation().executeShellCommand(command);
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(pipe)) {
            byte[] bytes = new byte[256];
            while (input.read(bytes) != -1) {
                // Drain the shell process before observing the network state.
            }
        }
    }

    @Test public void queuedWorkRunsWhenNetworkReturns() throws Exception {
        assumeTrue("The connectivity toggle is restricted to the dedicated emulator",
            "true".equals(InstrumentationRegistry.getArguments().getString("emulatorNetwork"))
                && "ranchu".equals(Build.HARDWARE) && "https://127.0.0.1:58443".equals(MobileClient.ORIGIN));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ConnectivityManager connectivity = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        OfflineStore store = OfflineStore.get(context);
        OfflineWorkspace workspace = new OfflineWorkspace(store);
        boolean original = Settings.Global.getInt(context.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0) != 0;
        JSONObject grant = new MobileClient().request("/fixtures/grant", new JSONObject(), null);
        OfflineStore.Session owner = store.transaction(db -> {
            OfflineStore.Session current = store.current(db);
            if (current.account != null) store.lock(db, current, true, true);
            store.activate(db, grant);
            return store.current(db);
        });
        try {
            assertTrue(new SyncCoordinator(store).run(0));
            airplane(true);
            waitFor(() -> connectivity.getActiveNetwork() == null, 20_000, "The emulator did not disconnect");
            workspace.edit(owner.generation, "note", "", "create", new JSONObject().put("title", "Reconnect fixture"), null);
            InstrumentationAccess.scheduleSync(context);
            Thread.sleep(1200);
            assertEquals(1, workspace.snapshot().getInt("pending"));
            airplane(false);
            waitFor(() -> {
                JSONObject snapshot = workspace.snapshot();
                return snapshot.getInt("pending") == 0 && "synchronized".equals(snapshot.getJSONObject("sync").getString("status"));
            }, 45_000, "WorkManager did not synchronize on reconnect");
        } finally {
            airplane(original);
            store.transaction(db -> { store.lock(db, owner, true, false); return null; });
            store.destroySignedOutKeys(owner.account);
        }
    }
}
