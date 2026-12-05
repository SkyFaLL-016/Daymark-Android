package dev.runsat.daymark;

import android.database.sqlite.SQLiteDatabase;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

final class OfflineWorkspace {
    private static final Set<String> KINDS = new HashSet<>(Arrays.asList("task", "project", "note", "preferences"));
    private final OfflineStore store;

    OfflineWorkspace(OfflineStore store) {
        this.store = store;
    }

    JSONObject state(SQLiteDatabase db, String account) throws Exception {
        JSONObject state = store.get(db, account, "metadata", "sync");
        return state == null ? new JSONObject() : state;
    }

    private void saveState(SQLiteDatabase db, String account, JSONObject state) throws Exception {
        store.put(db, account, "metadata", "sync", state);
        store.change(db);
    }

    private static void copyFields(JSONObject destination, JSONObject patch) throws Exception {
        Iterator<String> fields = patch.keys();
        while (fields.hasNext()) {
            String field = fields.next();
            destination.put(field, patch.get(field));
        }
    }

    private static boolean equalFields(JSONObject left, JSONObject right, JSONObject keys) throws Exception {
        Iterator<String> fields = keys.keys();
        while (fields.hasNext()) {
            String field = fields.next();
            if (!Objects.equals(left.opt(field), right.opt(field))) return false;
        }
        return true;
    }

    private static boolean live(JSONObject record) {
        return record != null && !record.optBoolean("deleted");
    }

    private Map<String, JSONObject> projected(SQLiteDatabase db, String account, JSONArray queue) throws Exception {
        Map<String, JSONObject> records = store.list(db, account, "base");
        for (int i = 0; i < queue.length(); i++) {
            JSONObject operation = queue.getJSONObject(i);
            String key = OfflineStore.entityKey(operation);
            JSONObject record = records.get(key);
            if ("delete".equals(operation.getString("action"))) {
                records.remove(key);
                continue;
            }
            JSONObject fields = live(record) ? new JSONObject(record.getJSONObject("fields").toString())
                : new JSONObject(operation.getJSONObject("basis").toString());
            copyFields(fields, operation.getJSONObject("fields"));
            records.put(key, new JSONObject().put("id", operation.getString("id"))
                .put("kind", operation.getString("kind"))
                .put("revision", live(record) ? record.getLong("revision") : 0)
                .put("fields", fields));
        }
        return records;
    }

    JSONObject snapshot() throws Exception {
        return store.transaction(db -> {
            OfflineStore.Session session = store.current(db);
            JSONObject snapshot = new JSONObject().put("generation", session.generation).put("change", session.change)
                .put("signed_in", session.account != null);
            if (session.account == null) {
                snapshot.put("sign_in_pending", store.device(db, "flow") != null);
                return snapshot;
            }
            JSONArray queue = store.queue(db, session.account);
            Map<String, JSONObject> records = projected(db, session.account, queue);
            JSONArray visible = new JSONArray();
            JSONArray errors = new JSONArray();
            for (JSONObject record : records.values()) {
                if (live(record)) visible.put(record);
            }
            for (int i = 0; i < queue.length(); i++) {
                JSONObject operation = queue.getJSONObject(i);
                if (operation.has("error")) {
                    JSONObject authoritative = store.get(db, session.account, "base", OfflineStore.entityKey(operation));
                    if (live(authoritative)) operation.put("current", authoritative);
                    errors.put(operation);
                }
            }
            JSONObject internal = state(db, session.account);
            JSONObject status = new JSONObject().put("ready", internal.optBoolean("ready"))
                .put("status", internal.optString("status", "")).put("last_sync", internal.optLong("last_sync"));
            return snapshot.put("records", visible).put("sync", status)
                .put("account_profile", internal.optJSONObject("account_profile"))
                .put("pending", queue.length()).put("conflicts", errors);
        });
    }

    void edit(long generation, String kind, String id, String action, JSONObject patch, JSONObject renderedFields) throws Exception {
        if (!KINDS.contains(kind) || !("create".equals(action) || "edit".equals(action) || "delete".equals(action))) {
            throw new IllegalArgumentException("Unknown workspace change");
        }
        store.transaction(db -> {
            OfflineStore.Session session = store.current(db);
            if (session.account == null || session.generation != generation || !state(db, session.account).optBoolean("ready")) {
                throw new IllegalStateException("Open the current workspace before making changes");
            }
            boolean create = "create".equals(action);
            String entityId = create ? UUID.randomUUID().toString() : UUID.fromString(id).toString();
            if ("preferences".equals(kind) && (!"edit".equals(action) || !session.account.equals(entityId))) {
                throw new IllegalArgumentException("Invalid workspace setting");
            }
            Map<String, JSONObject> view = projected(db, session.account, store.queue(db, session.account));
            JSONObject record = view.get(kind + ":" + entityId);
            if (!create && !live(record)) throw new IllegalStateException("This record is no longer available");
            JSONObject basis = create ? newRecordDefaults(kind) : record.getJSONObject("fields");
            if (create) {
                java.text.SimpleDateFormat clock = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US);
                clock.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                basis.put("created_at", clock.format(new java.util.Date()));
            }
            if (!create && (renderedFields == null || !equalFields(renderedFields, basis,
                "delete".equals(action) ? basis : patch))) {
                throw new IllegalStateException("This record changed while you were editing. Review the latest values.");
            }
            store.enqueue(db, session, new JSONObject().put("kind", kind).put("id", entityId)
                .put("action", action).put("operation_id", UUID.randomUUID().toString())
                .put("fields", patch).put("basis", basis));
            return null;
        });
    }

    private static JSONObject newRecordDefaults(String kind) throws Exception {
        JSONObject defaults = new JSONObject();
        if ("task".equals(kind)) {
            defaults.put("description", JSONObject.NULL).put("due_date", JSONObject.NULL)
                .put("project_id", JSONObject.NULL).put("priority", "Medium").put("completed", false);
        } else if ("project".equals(kind)) {
            defaults.put("description", JSONObject.NULL);
        } else if ("note".equals(kind)) {
            defaults.put("content", JSONObject.NULL);
        }
        return defaults;
    }

    private static boolean matchesArrival(JSONObject operation, JSONObject base) throws Exception {
        JSONObject before = operation.getJSONObject("basis");
        JSONObject current = base.getJSONObject("fields");
        if ("delete".equals(operation.getString("action"))) {
            JSONObject relevant = new JSONObject(before.toString());
            relevant.remove("updated_at");
            relevant.remove("created_at");
            return equalFields(before, current, relevant);
        }
        return equalFields(before, current, operation.getJSONObject("fields"));
    }

    JSONObject nextIntent(SQLiteDatabase db, OfflineStore.Session session) throws Exception {
        JSONArray queue = store.queue(db, session.account);
        Set<String> blocked = new HashSet<>();
        for (int i = 0; i < queue.length(); i++) {
            JSONObject operation = queue.getJSONObject(i);
            String key = OfflineStore.entityKey(operation);
            if (operation.has("error") || operation.has("ack_position")) {
                blocked.add(key);
                continue;
            }
            if (blocked.contains(key)) continue;
            if (operation.has("wire")) return operation;
            String parent = operation.getJSONObject("fields").optString("project_id", "");
            if (!parent.isEmpty() && blocked.contains("project:" + parent)) {
                blocked.add(key);
                continue;
            }
            JSONObject base = store.get(db, session.account, "base", key);
            boolean create = "create".equals(operation.getString("action"));
            if (!create && (!live(base) || !matchesArrival(operation, base))) {
                operation.put("error", live(base) ? "revision_conflict" : "deleted_or_missing")
                    .put("current", live(base) ? base : JSONObject.NULL);
                store.updateIntent(db, session.account, operation);
                blocked.add(key);
                continue;
            }
            JSONObject wire = new JSONObject().put("operation_id", operation.getString("operation_id"))
                .put("id", operation.getString("id")).put("kind", operation.getString("kind"))
                .put("action", operation.getString("action")).put("fields", operation.getJSONObject("fields"))
                .put("base_revision", create ? JSONObject.NULL : base.getLong("revision"));
            operation.put("wire", wire);
            store.updateIntent(db, session.account, operation);
            return operation;
        }
        return null;
    }

    void acknowledge(SQLiteDatabase db, OfflineStore.Session session, JSONObject operation, JSONObject outcome) throws Exception {
        if (!operation.getString("operation_id").equals(outcome.optString("operation_id"))) {
            throw new IllegalStateException("Unexpected synchronization response");
        }
        if ("accepted".equals(outcome.getString("status"))) {
            operation.put("ack_position", outcome.getLong("position"));
            store.updateIntent(db, session.account, operation);
            finishAcknowledged(db, session.account, state(db, session.account).optLong("published_position", -1));
            return;
        }
        JSONObject authoritative = outcome.optJSONObject("current");
        if ("revision_conflict".equals(outcome.optString("error")) && live(authoritative)
            && !"delete".equals(operation.getString("action")) && operation.optInt("rebases") < 3
            && matchesArrival(operation, authoritative)) {
            JSONObject wire = operation.getJSONObject("wire");
            wire.put("base_revision", authoritative.getLong("revision"));
            operation.put("rebases", operation.optInt("rebases") + 1);
            store.replaceIntent(db, session.account, operation.getString("operation_id"), operation);
            wire.put("operation_id", operation.getString("operation_id"));
            store.updateIntent(db, session.account, operation);
        } else {
            operation.put("error", outcome.optString("error", "rejected"))
                .put("current", authoritative == null ? JSONObject.NULL : authoritative);
            store.updateIntent(db, session.account, operation);
        }
    }

    void resolve(long generation, String operationId, String resolution, long shownRevision) throws Exception {
        store.transaction(db -> {
            OfflineStore.Session session = store.current(db);
            if (session.account == null || session.generation != generation) throw new IllegalStateException("Workspace changed");
            JSONArray queue = store.queue(db, session.account);
            for (int i = 0; i < queue.length(); i++) {
                JSONObject operation = queue.getJSONObject(i);
                if (!operationId.equals(operation.getString("operation_id")) || !operation.has("error")) continue;
                if ("keep_server".equals(resolution)) {
                    store.removeIntent(db, session.account, operationId);
                } else if ("recover_new".equals(resolution)) {
                    String kind = operation.getString("kind");
                    if ("preferences".equals(kind) || "delete".equals(operation.getString("action"))) {
                        throw new IllegalArgumentException("That change cannot become a new record");
                    }
                    JSONObject fields = new JSONObject(operation.getJSONObject("basis").toString());
                    copyFields(fields, operation.getJSONObject("fields"));
                    fields.remove("created_at");
                    fields.remove("updated_at");
                    JSONObject parent = store.get(db, session.account, "base", "project:" + fields.optString("project_id"));
                    if (fields.has("project_id") && !live(parent)) fields.put("project_id", JSONObject.NULL);
                    store.enqueue(db, session, new JSONObject().put("id", UUID.randomUUID().toString()).put("kind", kind)
                        .put("operation_id", UUID.randomUUID().toString()).put("action", "create")
                        .put("basis", newRecordDefaults(kind)).put("fields", fields));
                    store.removeIntent(db, session.account, operationId);
                } else if ("apply_mine".equals(resolution)) {
                    if ("create".equals(operation.getString("action"))) throw new IllegalArgumentException("Review the create conflict");
                    JSONObject authoritative = store.get(db, session.account, "base", OfflineStore.entityKey(operation));
                    if (!live(authoritative)) throw new IllegalStateException("This record is no longer available");
                    if (shownRevision != authoritative.getLong("revision")) {
                        throw new IllegalStateException("The record changed again. Review the newest server version.");
                    }
                    operation.put("basis", authoritative.getJSONObject("fields"));
                    operation.remove("wire");
                    operation.remove("error");
                    operation.remove("current");
                    store.replaceIntent(db, session.account, operationId, operation);
                } else {
                    throw new IllegalArgumentException("Unknown conflict resolution");
                }
                return null;
            }
            throw new IllegalStateException("No matching pending conflict");
        });
    }

    void bootstrapPage(SQLiteDatabase db, OfflineStore.Session session, JSONObject reply, boolean first) throws Exception {
        JSONObject state = state(db, session.account);
        if (first) store.clear(db, session.account, "stage");
        if (reply.optJSONObject("account_profile") != null) state.put("account_profile", reply.getJSONObject("account_profile"));
        JSONArray records = reply.getJSONArray("records");
        for (int i = 0; i < records.length(); i++) {
            applyRecord(db, session.account, "stage", records.getJSONObject(i));
        }
        state.put("building", true).put("page", reply.get("next_page"))
            .put("cursor", reply.getString("cursor")).put("position", reply.getLong("position"));
        if (reply.isNull("next_page")) state.put("catchup", true);
        saveState(db, session.account, state);
    }

    void restartBootstrap(SQLiteDatabase db, OfflineStore.Session session) throws Exception {
        JSONObject state = state(db, session.account);
        state.remove("cursor");
        state.remove("page");
        state.remove("building");
        state.remove("catchup");
        store.clear(db, session.account, "group");
        store.clear(db, session.account, "stage");
        saveState(db, session.account, state);
    }

    private void applyRecord(SQLiteDatabase db, String account, String bucket, JSONObject record) throws Exception {
        String key = OfflineStore.entityKey(record);
        JSONObject previous = store.get(db, account, bucket, key);
        if (previous == null || previous.getLong("revision") <= record.getLong("revision")) {
            store.put(db, account, bucket, key, record);
        }
    }

    void changes(SQLiteDatabase db, OfflineStore.Session session, JSONObject reply) throws Exception {
        String user = session.account;
        JSONObject state = state(db, user);
        if (reply.optJSONObject("account_profile") != null) state.put("account_profile", reply.getJSONObject("account_profile"));
        long expected = state.getLong("position");
        String destination = state.optBoolean("catchup") ? "stage" : "base";
        JSONArray entries = reply.getJSONArray("changes");
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.getJSONObject(i);
            long position = entry.getLong("position");
            if (position != ++expected || entry.getLong("group_end") < position) throw new IllegalStateException("Change feed is not contiguous");
            String id = Long.toString(position);
            store.put(db, user, "group", id, entry);
            if (position == entry.getLong("group_end")) {
                for (JSONObject pending : store.list(db, user, "group").values()) {
                    JSONObject record = pending.optJSONObject("record");
                    if (pending.optBoolean("deleted")) {
                        record = new JSONObject().put("id", pending.getString("id")).put("kind", pending.getString("kind"))
                            .put("revision", pending.getLong("revision")).put("deleted", true);
                    }
                    if (record != null) applyRecord(db, user, destination, record);
                }
                store.clear(db, user, "group");
                if ("base".equals(destination)) state.put("published_position", position);
            }
        }
        if (expected != reply.getLong("position")) throw new IllegalStateException("Change feed checkpoint mismatch");
        if (state.optBoolean("catchup") && !reply.getBoolean("has_more")) {
            if (!store.list(db, user, "group").isEmpty()) throw new IllegalStateException("Change feed ended inside a transaction");
            store.clear(db, user, "base");
            for (JSONObject record : store.list(db, user, "stage").values()) applyRecord(db, user, "base", record);
            store.clear(db, user, "stage");
            state.put("ready", true).put("published_position", expected);
            state.remove("building");
            state.remove("catchup");
            state.remove("page");
        }
        state.put("cursor", reply.getString("cursor")).put("position", expected);
        finishAcknowledged(db, user, state.optLong("published_position", -1));
        saveState(db, user, state);
    }

    private void finishAcknowledged(SQLiteDatabase db, String account, long published) throws Exception {
        JSONArray queue = store.queue(db, account);
        for (int i = 0; i < queue.length(); i++) {
            JSONObject operation = queue.getJSONObject(i);
            if (operation.has("ack_position") && operation.getLong("ack_position") <= published) {
                store.removeIntent(db, account, operation.getString("operation_id"));
            }
        }
    }

    void syncStatus(SQLiteDatabase db, OfflineStore.Session session, String status, long retryAt) throws Exception {
        syncStatus(db, session, status, retryAt, 0);
    }

    void syncStatus(SQLiteDatabase db, OfflineStore.Session session, String status, long retryAt, long serverRetryAt) throws Exception {
        JSONObject state = state(db, session.account);
        state.put("status", status).put("retry_at", retryAt)
            .put("server_retry_at", serverRetryAt);
        if ("synchronized".equals(status)) state.put("last_sync", System.currentTimeMillis());
        saveState(db, session.account, state);
    }
}
