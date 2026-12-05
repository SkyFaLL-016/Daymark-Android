package dev.runsat.daymark;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class OfflineWorkspaceTest {
    private static final String OWNER = "00000000-0000-4000-8000-000000000001";
    private static final String OTHER = "00000000-0000-4000-8000-000000000002";
    private static final String DRAFT = "DRAFT_TEST_PAYLOAD_MUST_BE_ENCRYPTED";

    private JSONObject grant(String account) throws Exception {
        return new JSONObject().put("account_id", account).put("device_id", account)
            .put("access_token", "ACCESS_TEST_VALUE_MUST_BE_ENCRYPTED").put("revoke_token", "synthetic revoke");
    }

    private OfflineStore.Session activate(OfflineStore store, String account) throws Exception {
        return store.transaction(db -> {
            store.activate(db, grant(account));
            OfflineWorkspace workspace = new OfflineWorkspace(store);
            OfflineStore.Session session = store.current(db);
            workspace.bootstrapPage(db, session, new JSONObject().put("records", new JSONArray())
                .put("next_page", JSONObject.NULL).put("cursor", "fixture").put("position", 0), true);
            workspace.changes(db, session, new JSONObject().put("changes", new JSONArray())
                .put("cursor", "fixture").put("position", 0).put("has_more", false));
            return session;
        });
    }

    @Test public void durableQueueIsEncryptedAndSealedAcrossOfflineAccountSwitch() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String name = "workspace-test-" + UUID.randomUUID() + ".db";
        OfflineStore initial = new OfflineStore(context, name);
        OfflineStore.Session owner = activate(initial, OWNER);
        new OfflineWorkspace(initial).edit(owner.generation, "note", "", "create",
            new JSONObject().put("title", "Private draft").put("content", DRAFT), null);
        initial.close();

        OfflineStore reopened = new OfflineStore(context, name);
        OfflineWorkspace workspace = new OfflineWorkspace(reopened);
        assertEquals(1, workspace.snapshot().getInt("pending"));
        try (FileInputStream input = new FileInputStream(context.getDatabasePath(name));
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[1024];
            int read;
            while ((read = input.read(buffer)) != -1) bytes.write(buffer, 0, read);
            String raw = new String(bytes.toByteArray(), StandardCharsets.ISO_8859_1);
            assertFalse(raw.contains(DRAFT));
            assertFalse(raw.contains("ACCESS_TEST_VALUE_MUST_BE_ENCRYPTED"));
        }
        reopened.transaction(db -> { reopened.lock(db, owner, true, false); return null; });
        reopened.destroySignedOutKeys(OWNER);
        assertFalse(workspace.snapshot().getBoolean("signed_in"));
        OfflineStore.Session other = activate(reopened, OTHER);
        assertEquals(0, workspace.snapshot().getInt("pending"));
        assertFalse(workspace.snapshot().toString().contains(DRAFT));
        assertFalse(reopened.transaction(db -> reopened.active(db, owner)));
        reopened.transaction(db -> { reopened.lock(db, other, true, false); return null; });
        activate(reopened, OWNER);
        assertTrue(workspace.snapshot().toString().contains(DRAFT));
        reopened.close();
    }
}
