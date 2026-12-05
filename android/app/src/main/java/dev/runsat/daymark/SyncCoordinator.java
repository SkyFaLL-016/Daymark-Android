package dev.runsat.daymark;

import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.ReentrantLock;

final class SyncCoordinator {
    private static final ReentrantLock RUNNER = new ReentrantLock();
    private static final int MAX_PAGES = 120;
    private static final int MAX_MUTATIONS = 40;
    private final OfflineStore store;
    private final OfflineWorkspace workspace;
    private final MobileClient client;

    SyncCoordinator(OfflineStore store) {
        this.store = store;
        this.workspace = new OfflineWorkspace(store);
        this.client = new MobileClient();
    }

    private static final class SessionChanged extends Exception {}

    private void requireActive(OfflineStore.Session session) throws Exception {
        if (!store.transaction(db -> store.active(db, session))) throw new SessionChanged();
    }

    String accountSettingsUrl() throws Exception {
        RUNNER.lockInterruptibly();
        try {
            OfflineStore.Session session = store.transaction(store::current);
            requireActive(session);
            JSONObject result = request(session, "/auth/account-link", new JSONObject());
            String url = result.getString("url");
            if (!url.startsWith(MobileClient.ORIGIN + "/mobile/account/") ||
                !url.substring((MobileClient.ORIGIN + "/mobile/account/").length()).matches("[A-Za-z0-9_-]{43}")) {
                throw new IllegalStateException("Invalid account settings address");
            }
            return url;
        } finally {
            RUNNER.unlock();
        }
    }

    private JSONObject request(OfflineStore.Session session, String path, JSONObject payload) throws Exception {
        JSONObject credentials = store.transaction(db -> {
            if (!store.active(db, session)) throw new SessionChanged();
            return store.get(db, session.account, "credentials", "grant");
        });
        if (credentials == null) throw new SessionChanged();
        try {
            requireActive(session);
            return client.request(path, payload, credentials.getString("access_token"));
        } catch (MobileClient.Failure failure) {
            if (failure.status != 401) throw failure;
        }
        requireActive(session);
        JSONObject refreshed;
        try {
            refreshed = client.request("/auth/refresh", new JSONObject()
                .put("device_id", credentials.getString("device_id"))
                .put("refresh_token", credentials.getString("refresh_token")), null);
        } catch (MobileClient.Failure failure) {
            if (failure.status != 401) throw failure;
            store.transaction(db -> {
                store.lock(db, session, false, false);
                return null;
            });
            store.destroySignedOutKeys(session.account);
            throw new SessionChanged();
        }
        if (!session.account.equals(refreshed.getString("account_id")) ||
            !credentials.getString("device_id").equals(refreshed.getString("device_id"))) {
            throw new IllegalStateException("Refreshed account identity changed");
        }
        refreshed.put("revoke_token", credentials.getString("revoke_token"));
        store.transaction(db -> {
            if (!store.active(db, session)) throw new SessionChanged();
            store.put(db, session.account, "credentials", "grant", refreshed);
            return null;
        });
        requireActive(session);
        return client.request(path, payload, refreshed.getString("access_token"));
    }

    private boolean pull(OfflineStore.Session session) throws Exception {
        for (int page = 0; page < MAX_PAGES; page++) {
            JSONObject state = store.transaction(db -> {
                if (!store.active(db, session)) throw new SessionChanged();
                return workspace.state(db, session.account);
            });
            boolean bootstrap = !state.has("cursor") || state.optBoolean("building") && !state.optBoolean("catchup");
            String next = state.optString("page", "");
            String path = bootstrap ? "/sync/bootstrap" + (next.isEmpty() ? "" : "?page=" + Uri.encode(next))
                : "/sync/changes?cursor=" + Uri.encode(state.getString("cursor"));
            JSONObject reply;
            try {
                reply = request(session, path, null);
            } catch (MobileClient.Failure error) {
                if (error.status != 410 && !(error.status == 400 && "invalid_bootstrap_page".equals(error.code))) throw error;
                store.transaction(db -> {
                    if (!store.active(db, session)) throw new SessionChanged();
                    workspace.restartBootstrap(db, session);
                    return null;
                });
                continue;
            }
            store.transaction(db -> {
                if (!store.active(db, session)) throw new SessionChanged();
                if (bootstrap) {
                    workspace.bootstrapPage(db, session, reply, next.isEmpty());
                } else {
                    workspace.changes(db, session, reply);
                }
                return null;
            });
            if (!bootstrap && !reply.getBoolean("has_more")) return true;
        }
        return false;
    }

    private boolean revokeOldSessions() throws Exception {
        boolean pending = false;
        Map<String, JSONObject> revoke = store.transaction(store::revocations);
        for (Map.Entry<String, JSONObject> item : revoke.entrySet()) {
            try {
                client.request("/auth/revoke", item.getValue(), null);
                store.transaction(db -> {
                    store.removeRevocation(db, item.getKey());
                    return null;
                });
            } catch (IOException failure) {
                pending = true;
            }
        }
        return pending;
    }

    private void status(OfflineStore.Session session, String status, long retryAt) throws Exception {
        store.transaction(db -> {
            if (store.active(db, session)) workspace.syncStatus(db, session, status, retryAt);
            return null;
        });
    }

    boolean run(int attempt) throws Exception {
        return run(attempt, false);
    }

    boolean run(int attempt, boolean manual) throws Exception {
        if (!RUNNER.tryLock()) return false;
        try {
            boolean revocationsPending = revokeOldSessions();
            OfflineStore.Session session = store.transaction(store::current);
            if (session.account == null) return !revocationsPending;
            long retryAt = store.transaction(db -> workspace.state(db, session.account).optLong("retry_at"));
            long serverRetryAt = store.transaction(db ->
                workspace.state(db, session.account).optLong("server_retry_at", retryAt));
            long now = System.currentTimeMillis();
            if (serverRetryAt > now || (!manual && retryAt > now)) return false;
            status(session, "syncing", 0);
            try {
                if (!pull(session)) return false;
                for (int sent = 0; sent < MAX_MUTATIONS; sent++) {
                    JSONObject operation = store.transaction(db -> {
                        if (!store.active(db, session)) throw new SessionChanged();
                        return workspace.nextIntent(db, session);
                    });
                    if (operation == null) {
                        boolean pending = store.transaction(db -> store.queue(db, session.account).length() != 0);
                        status(session, pending ? "error" : "synchronized", 0);
                        return !revocationsPending;
                    }
                    JSONObject outcome;
                    try {
                        JSONObject payload = new JSONObject().put("operations", new JSONArray().put(operation.getJSONObject("wire")));
                        outcome = request(session, "/sync/mutations", payload).getJSONArray("results").getJSONObject(0);
                    } catch (MobileClient.Failure error) {
                        if (error.status != 413) throw error;
                        outcome = new JSONObject().put("operation_id", operation.getString("operation_id"))
                            .put("status", "invalid").put("error", error.code);
                    }
                    JSONObject reply = outcome;
                    store.transaction(db -> {
                        if (!store.active(db, session)) throw new SessionChanged();
                        workspace.acknowledge(db, session, operation, reply);
                        return null;
                    });
                    if (!pull(session)) return false;
                }
                return false;
            } catch (SessionChanged ignored) {
                return true;
            } catch (IOException network) {
                if (BuildConfig.DEBUG) {
                    android.util.Log.w("DaymarkSync", network instanceof MobileClient.Failure
                        ? "HTTP status: " + ((MobileClient.Failure) network).status
                        : "Transport failure: " + network.getClass().getSimpleName());
                }
                long retryAfter = network instanceof MobileClient.Failure ? ((MobileClient.Failure) network).retryMillis : 0;
                if (network instanceof MobileClient.Failure && ((MobileClient.Failure) network).status == 429 && retryAfter == 0) retryAfter = 60_000L;
                final long serverDelay = retryAfter;
                long backoff = Math.min(30 * 60_000L, 10_000L << Math.min(attempt, 8));
                long jitter = ThreadLocalRandom.current().nextLong(1_000L, 5_000L);
                long failedAt = System.currentTimeMillis();
                store.transaction(db -> {
                    if (store.active(db, session)) {
                        workspace.syncStatus(db, session, "error",
                            failedAt + Math.max(serverDelay, backoff + jitter),
                            serverDelay > 0 ? failedAt + serverDelay : 0);
                    }
                    return null;
                });
                return false;
            } catch (Exception error) {
                if (BuildConfig.DEBUG) {
                    android.util.Log.w("DaymarkSync", "Sync failure: " + error.getClass().getSimpleName());
                }
                status(session, "error", 0);
                return true;
            }
        } finally {
            RUNNER.unlock();
        }
    }
}
