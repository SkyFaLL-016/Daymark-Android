package dev.runsat.daymark;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.util.Base64;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

@CapacitorPlugin(name = "DaymarkWorkspace")
public final class DaymarkWorkspace extends Plugin {
    private static final ExecutorService OPERATIONS = Executors.newSingleThreadExecutor();
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");

    interface Command {
        JSONObject run(OfflineStore store, OfflineWorkspace workspace) throws Exception;
    }

    private void run(PluginCall call, Command command) {
        OPERATIONS.execute(() -> {
            try {
                OfflineStore store = OfflineStore.get(getContext());
                JSONObject result = command.run(store, new OfflineWorkspace(store));
                call.resolve(result == null ? new JSObject() : new JSObject(result.toString()));
            } catch (IllegalArgumentException ignored) {
                call.reject("Check the submitted changes and try again", "invalid_input");
            } catch (IllegalStateException ignored) {
                call.reject("The workspace changed or local storage is unavailable. Review your changes and try again.", "workspace_unavailable");
            } catch (Exception ignored) {
                call.reject("Daymark could not complete the request. Your saved local changes are still queued when recoverable.", "request_failed");
            }
        });
    }

    private static String encoded(byte[] value) {
        return Base64.encodeToString(value, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private boolean online() {
        ConnectivityManager manager = (ConnectivityManager) getContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        Network network = manager.getActiveNetwork();
        NetworkCapabilities caps = network == null ? null : manager.getNetworkCapabilities(network);
        return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    @PluginMethod
    public void snapshot(PluginCall call) {
        run(call, (store, workspace) -> workspace.snapshot().put("online", online()));
    }

    @PluginMethod
    public void heartbeat(PluginCall call) {
        run(call, (store, workspace) -> store.transaction(db -> new JSONObject()
            .put("change", store.current(db).change).put("online", online())));
    }

    @PluginMethod
    public void beginSignIn(PluginCall call) {
        run(call, (store, workspace) -> {
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            String verifier = encoded(random);
            String challenge = encoded(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
            JSONObject remote = new MobileClient().request("/auth/start", new JSONObject().put("challenge", challenge), null);
            String id = remote.getString("request_id");
            if (!TOKEN.matcher(id).matches()) throw new IllegalStateException("Invalid authorization request");
            store.transaction(db -> {
                if (store.current(db).account != null) throw new IllegalStateException("Sign out before switching accounts");
                store.device(db, "flow", new JSONObject().put("request_id", id).put("verifier", verifier));
                store.change(db);
                return null;
            });
            openBrowser(getActivity(), Uri.parse(MobileClient.ORIGIN + "/mobile/authorize/" + id));
            return null;
        });
    }

    private static void openBrowser(Activity activity, Uri uri) {
        activity.runOnUiThread(() -> activity.startActivity(new Intent(Intent.ACTION_VIEW, uri)));
    }

    private static void finish(Context context, String requestId, String code) throws Exception {
        if (code == null || !TOKEN.matcher(code).matches()) throw new IllegalArgumentException("Invalid one-time code");
        OfflineStore store = OfflineStore.get(context);
        JSONObject flow = store.transaction(db -> store.device(db, "flow"));
        if (flow == null || requestId != null && !requestId.equals(flow.getString("request_id"))) {
            throw new IllegalStateException("Authorization request does not match");
        }
        JSONObject payload = new JSONObject().put("request_id", flow.getString("request_id"))
            .put("verifier", flow.getString("verifier")).put("code", code);
        JSONObject grant = new MobileClient().request("/auth/exchange", payload, null);
        store.transaction(db -> {
            JSONObject current = store.device(db, "flow");
            if (current == null || !current.getString("request_id").equals(flow.getString("request_id"))) {
                throw new IllegalStateException("Authorization request changed");
            }
            store.activate(db, grant);
            return null;
        });
        DaymarkSyncWorker.start(context);
    }

    static void receiveLink(Context context, Uri uri) {
        Uri expected = Uri.parse(MobileClient.ORIGIN);
        if (uri == null || !"https".equals(uri.getScheme()) || !expected.getAuthority().equals(uri.getAuthority())
            || !"/mobile/return".equals(uri.getPath()) || uri.getEncodedFragment() == null) return;
        Uri data = Uri.parse("https://localhost/?" + uri.getEncodedFragment());
        String id = data.getQueryParameter("request");
        if (id == null || !TOKEN.matcher(id).matches()) return;
        OPERATIONS.execute(() -> {
            try {
                finish(context, id, data.getQueryParameter("code"));
            } catch (Exception ignored) {
                // The user can retry the one-time code from the sign-in screen.
            }
        });
    }

    @PluginMethod
    public void completeSignIn(PluginCall call) {
        run(call, (store, workspace) -> {
            finish(getContext(), null, call.getString("code", "").trim());
            return null;
        });
    }

    @PluginMethod
    public void edit(PluginCall call) {
        run(call, (store, workspace) -> {
            workspace.edit(call.getData().optLong("generation", -1L), call.getString("kind", ""), call.getString("id", ""),
                call.getString("action", ""), call.getObject("fields", new JSObject()), call.getObject("basis"));
            DaymarkSyncWorker.schedule(getContext());
            return null;
        });
    }

    @PluginMethod
    public void resolveConflict(PluginCall call) {
        run(call, (store, workspace) -> {
            workspace.resolve(call.getData().optLong("generation", -1L), call.getString("operation_id", ""),
                call.getString("resolution", ""), call.getData().optLong("shown_revision", -1L));
            DaymarkSyncWorker.schedule(getContext());
            return null;
        });
    }

    @PluginMethod
    public void signOut(PluginCall call) {
        run(call, (store, workspace) -> {
            OfflineStore.Session session = store.transaction(db -> {
                OfflineStore.Session active = store.current(db);
                if (active.generation != call.getData().optLong("generation", -1L)) throw new IllegalStateException("Workspace changed");
                store.lock(db, active, true, call.getBoolean("discard_pending", false));
                return active;
            });
            if (session.account != null) store.destroySignedOutKeys(session.account);
            DaymarkSyncWorker.schedule(getContext());
            return null;
        });
    }

    @PluginMethod
    public void sync(PluginCall call) {
        if (call.getBoolean("manual", false)) {
            DaymarkSyncWorker.retryNow(getContext());
        } else {
            DaymarkSyncWorker.reconnect(getContext());
        }
        call.resolve();
    }

    @PluginMethod
    public void openHostedPage(PluginCall call) {
        String page = call.getString("page", "");
        if (page.equals("settings") || page.equals("change-password")) {
            run(call, (store, workspace) -> {
                String address = new SyncCoordinator(store).accountSettingsUrl() + (page.equals("change-password") ? "/password" : "");
                java.util.concurrent.FutureTask<Void> launch = new java.util.concurrent.FutureTask<>(() -> {
                    getActivity().startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(address)));
                    return null;
                });
                getActivity().runOnUiThread(launch);
                launch.get(15, java.util.concurrent.TimeUnit.SECONDS);
                return null;
            });
            return;
        }
        if (page.equals("android-app")) {
            openBrowser(getActivity(), Uri.parse("https://github.com/SkyFaLL-016/Daymark-Android/releases/latest"));
            call.resolve();
            return;
        }
        if (!(page.equals("register") || page.equals("forgot-password")
            || page.equals("privacy") || page.equals("terms") || page.equals("contact"))) {
            call.reject("Invalid Daymark page");
            return;
        }
        openBrowser(getActivity(), Uri.parse(MobileClient.ORIGIN + "/" + page));
        call.resolve();
    }
}
