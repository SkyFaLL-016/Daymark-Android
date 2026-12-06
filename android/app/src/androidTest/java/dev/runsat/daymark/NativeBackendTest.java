package dev.runsat.daymark;

import dev.runsat.daymark.InstrumentationAccess.MobileClient;
import dev.runsat.daymark.InstrumentationAccess.OfflineStore;
import dev.runsat.daymark.InstrumentationAccess.OfflineWorkspace;
import dev.runsat.daymark.InstrumentationAccess.SyncCoordinator;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.UUID;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

@RunWith(AndroidJUnit4.class)
public class NativeBackendTest {
    private final MobileClient client = new MobileClient();

    private JSONObject fixture(String path, JSONObject body) throws Exception {
        return client.request("/fixtures/" + path, body, null);
    }

    private static JSONObject item(JSONObject view, String kind, String title) throws Exception {
        JSONArray records = view.getJSONArray("records");
        for (int i = 0; i < records.length(); i++) {
            JSONObject record = records.getJSONObject(i);
            JSONObject fields = record.getJSONObject("fields");
            if (kind.equals(record.getString("kind")) && title.equals(fields.optString("title", fields.optString("name")))) {
                return record;
            }
        }
        throw new AssertionError("Fixture record missing: " + kind);
    }

    private void remoteTitle(OfflineStore store, OfflineStore.Session session, JSONObject item, String title) throws Exception {
        String token = store.transaction(db -> store.get(db, session.account, "credentials", "grant").getString("access_token"));
        JSONObject op = new JSONObject().put("operation_id", UUID.randomUUID().toString()).put("kind", "note")
            .put("id", item.getString("id")).put("base_revision", item.getLong("revision"))
            .put("action", "edit").put("fields", new JSONObject().put("title", title));
        JSONObject reply = client.request("/sync/mutations", new JSONObject().put("operations", new JSONArray().put(op)), token);
        assertEquals("accepted", reply.getJSONArray("results").getJSONObject(0).getString("status"));
    }

    @Test public void offlineDraftReplayConflictRefreshAndAccountSwitch() throws Exception {
        assumeTrue("Loopback TLS fixture is opt-in",
            "true".equals(InstrumentationRegistry.getArguments().getString("nativeBackend"))
                && "https://127.0.0.1:58443".equals(MobileClient.ORIGIN));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String name = "native-acceptance-" + UUID.randomUUID() + ".db";
        JSONObject grant = fixture("grant", new JSONObject());
        try (OfflineStore initial = new OfflineStore(context, name)) {
            OfflineStore.Session owner = initial.transaction(db -> {
                initial.activate(db, grant);
                return initial.current(db);
            });
            assertTrue(new SyncCoordinator(initial).run(0));
            OfflineWorkspace workspace = new OfflineWorkspace(initial);
            workspace.edit(owner.generation, "note", "", "create", new JSONObject()
                .put("title", "Offline draft").put("content", "Private fixture content"), null);
            assertEquals(1, workspace.snapshot().getInt("pending"));
        }
        try (OfflineStore store = new OfflineStore(context, name)) {
            OfflineWorkspace workspace = new OfflineWorkspace(store);
            SyncCoordinator sync = new SyncCoordinator(store);
            OfflineStore.Session owner = store.transaction(store::current);
            fixture("drop-next-reply", new JSONObject());
            assertFalse(sync.run(0));
            assertEquals(1, workspace.snapshot().getInt("pending"));
            store.transaction(db -> { workspace.syncStatus(db, owner, "error", 0); return null; });
            assertTrue(sync.run(1));
            assertEquals(0, workspace.snapshot().getInt("pending"));
            JSONObject saved = item(workspace.snapshot(), "note", "Offline draft");
            assertEquals(1, saved.getLong("revision"));
            workspace.edit(owner.generation, "note", saved.getString("id"), "edit",
                new JSONObject().put("title", "Offline edit"), saved.getJSONObject("fields"));
            remoteTitle(store, owner, saved, "Server edit");
            assertTrue(sync.run(0));
            JSONObject conflict = workspace.snapshot().getJSONArray("conflicts").getJSONObject(0);
            assertEquals("revision_conflict", conflict.getString("error"));
            assertEquals("Server edit", conflict.getJSONObject("current").getJSONObject("fields").getString("title"));
            assertEquals("Offline edit", conflict.getJSONObject("fields").getString("title"));
            workspace.resolve(owner.generation, conflict.getString("operation_id"), "apply_mine",
                conflict.getJSONObject("current").getLong("revision"));
            fixture("expire-access", new JSONObject().put("device_id", grant.getString("device_id")));
            assertTrue(sync.run(0));
            JSONObject merged = item(workspace.snapshot(), "note", "Offline edit");
            assertEquals(3, merged.getLong("revision"));
            assertEquals(0, workspace.snapshot().getInt("pending"));
            workspace.edit(owner.generation, "note", merged.getString("id"), "delete", new JSONObject(),
                merged.getJSONObject("fields"));
            assertTrue(sync.run(0));
            assertFalse(workspace.snapshot().toString().contains("Private fixture content"));
            workspace.edit(owner.generation, "note", "", "create", new JSONObject().put("title", "Sealed draft"), null);
            store.transaction(db -> { store.lock(db, owner, true, false); return null; });
            store.destroySignedOutKeys(owner.account);
            JSONObject other = fixture("grant", new JSONObject());
            store.transaction(db -> { store.activate(db, other); return null; });
            assertTrue(sync.run(0));
            assertEquals(0, workspace.snapshot().getInt("pending"));
            assertFalse(workspace.snapshot().toString().contains("Sealed draft"));
            assertEquals(1, store.transaction(db -> store.queue(db, owner.account)).length());

            OfflineStore.Session next = store.transaction(store::current);
            workspace.edit(next.generation, "project", "", "create", new JSONObject().put("name", "Offline project"), null);
            JSONObject project = item(workspace.snapshot(), "project", "Offline project");
            workspace.edit(next.generation, "task", "", "create", new JSONObject().put("title", "Offline task")
                .put("project_id", project.getString("id")).put("due_date", "2026-12-20"), null);
            JSONObject task = item(workspace.snapshot(), "task", "Offline task");
            workspace.edit(next.generation, "task", task.getString("id"), "edit",
                new JSONObject().put("completed", true), task.getJSONObject("fields"));
            assertTrue(sync.run(0));
            assertEquals(0, workspace.snapshot().getInt("pending"));
            project = item(workspace.snapshot(), "project", "Offline project");
            workspace.edit(next.generation, "project", project.getString("id"), "delete", new JSONObject(), project.getJSONObject("fields"));
            assertTrue(sync.run(0));
            task = item(workspace.snapshot(), "task", "Offline task");
            assertTrue(task.getJSONObject("fields").getBoolean("completed"));
            assertTrue(task.getJSONObject("fields").isNull("project_id"));
            assertEquals("2026-12-20", task.getJSONObject("fields").getString("due_date"));
        }
    }
}
