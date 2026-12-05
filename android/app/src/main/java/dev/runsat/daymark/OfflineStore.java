package dev.runsat.daymark;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

final class OfflineStore extends SQLiteOpenHelper {
    private static final String DEVICE = "device";
    private static final Pattern ACCOUNT = Pattern.compile("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}");
    private static OfflineStore singleton;
    private final KeystoreBox keys;

    static synchronized OfflineStore get(Context context) throws Exception {
        if (singleton == null) singleton = new OfflineStore(context.getApplicationContext(), "daymark-workspace.db");
        return singleton;
    }

    OfflineStore(Context context, String databaseName) throws Exception {
        super(context, databaseName, null, 1);
        keys = new KeystoreBox();
        setWriteAheadLoggingEnabled(true);
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.execSQL("PRAGMA synchronous=FULL");
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE records(account TEXT NOT NULL, bucket TEXT NOT NULL, id TEXT NOT NULL,"
            + " payload BLOB NOT NULL, PRIMARY KEY(account,bucket,id)) WITHOUT ROWID");
        db.execSQL("CREATE TABLE outbox(sequence INTEGER PRIMARY KEY AUTOINCREMENT, account TEXT NOT NULL,"
            + " id TEXT NOT NULL, payload BLOB NOT NULL, UNIQUE(account,id))");
        db.execSQL("CREATE INDEX outbox_account_order ON outbox(account,sequence)");
        db.execSQL("CREATE TABLE runtime(id INTEGER PRIMARY KEY CHECK(id=1), account TEXT, generation INTEGER NOT NULL,"
            + " change_number INTEGER NOT NULL)");
        db.execSQL("INSERT INTO runtime(id,generation,change_number) VALUES(1,0,0)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int older, int newer) {
        throw new IllegalStateException("Workspace database migration unavailable");
    }

    interface Transaction<T> {
        T run(SQLiteDatabase db) throws Exception;
    }

    synchronized <T> T transaction(Transaction<T> action) throws Exception {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            T result = action.run(db);
            db.setTransactionSuccessful();
            return result;
        } finally {
            db.endTransaction();
        }
    }

    static final class Session {
        final String account;
        final long generation;
        final long change;
        Session(String account, long generation, long change) {
            this.account = account;
            this.generation = generation;
            this.change = change;
        }
    }

    Session current(SQLiteDatabase db) {
        try (Cursor row = db.rawQuery("SELECT account,generation,change_number FROM runtime WHERE id=1", null)) {
            if (!row.moveToFirst()) throw new IllegalStateException("Workspace session missing");
            return new Session(row.getString(0), row.getLong(1), row.getLong(2));
        }
    }

    boolean active(SQLiteDatabase db, Session expected) {
        Session actual = current(db);
        return expected.account != null && expected.account.equals(actual.account) && expected.generation == actual.generation;
    }

    void change(SQLiteDatabase db) {
        db.execSQL("UPDATE runtime SET change_number=change_number+1 WHERE id=1");
    }

    private String compartment(String account, String bucket) {
        String prefix = account.equals(DEVICE) ? "device" : (bucket.equals("credentials") ? "credential." : "data.") + account;
        return getDatabaseName() + "." + prefix;
    }

    private String binding(String account, String bucket, String id) {
        return getDatabaseName() + "|" + account + "|" + bucket + "|" + id;
    }

    private byte[] seal(SQLiteDatabase db, String account, String bucket, String id, JSONObject value) throws Exception {
        String query;
        String[] parameters;
        if (account.equals(DEVICE)) {
            query = "SELECT 1 FROM records WHERE account=? LIMIT 1";
            parameters = new String[]{account};
        } else if (bucket.equals("credentials")) {
            query = "SELECT 1 FROM records WHERE account=? AND bucket='credentials' LIMIT 1";
            parameters = new String[]{account};
        } else {
            query = "SELECT 1 FROM records WHERE account=? AND bucket<>'credentials' "
                + "UNION ALL SELECT 1 FROM outbox WHERE account=? LIMIT 1";
            parameters = new String[]{account, account};
        }
        try (Cursor existing = db.rawQuery(query, parameters)) {
            // Existing ciphertext is proof that this compartment already had a key.
            return keys.seal(compartment(account, bucket), binding(account, bucket, id), value.toString(),
                !existing.moveToFirst());
        }
    }

    private JSONObject open(String account, String bucket, String id, byte[] value) throws Exception {
        return new JSONObject(keys.open(compartment(account, bucket), binding(account, bucket, id), value));
    }

    JSONObject get(SQLiteDatabase db, String account, String bucket, String id) throws Exception {
        try (Cursor row = db.query("records", new String[]{"payload"}, "account=? AND bucket=? AND id=?",
            new String[]{account, bucket, id}, null, null, null)) {
            return row.moveToFirst() ? open(account, bucket, id, row.getBlob(0)) : null;
        }
    }

    void put(SQLiteDatabase db, String account, String bucket, String id, JSONObject value) throws Exception {
        ContentValues row = new ContentValues();
        row.put("account", account);
        row.put("bucket", bucket);
        row.put("id", id);
        row.put("payload", seal(db, account, bucket, id, value));
        if (db.insertWithOnConflict("records", null, row, SQLiteDatabase.CONFLICT_REPLACE) == -1
            && get(db, account, bucket, id) == null) {
            throw new IllegalStateException("Unable to store workspace record");
        }
    }

    Map<String, JSONObject> list(SQLiteDatabase db, String account, String bucket) throws Exception {
        Map<String, JSONObject> result = new LinkedHashMap<>();
        try (Cursor rows = db.query("records", new String[]{"id", "payload"}, "account=? AND bucket=?",
            new String[]{account, bucket}, null, null, "id")) {
            while (rows.moveToNext()) {
                String id = rows.getString(0);
                result.put(id, open(account, bucket, id, rows.getBlob(1)));
            }
        }
        return result;
    }

    void clear(SQLiteDatabase db, String account, String bucket) {
        db.delete("records", "account=? AND bucket=?", new String[]{account, bucket});
    }

    void remove(SQLiteDatabase db, String account, String bucket, String id) {
        db.delete("records", "account=? AND bucket=? AND id=?", new String[]{account, bucket, id});
    }

    JSONObject device(SQLiteDatabase db, String id) throws Exception {
        return get(db, DEVICE, "auth", id);
    }

    void device(SQLiteDatabase db, String id, JSONObject value) throws Exception {
        put(db, DEVICE, "auth", id, value);
    }

    void activate(SQLiteDatabase db, JSONObject grant) throws Exception {
        String account = grant.getString("account_id");
        if (!ACCOUNT.matcher(account).matches()) throw new IllegalArgumentException("Invalid account identity");
        Session existing = current(db);
        if (existing.account != null && !existing.account.equals(account)) {
            throw new IllegalStateException("Lock the current workspace before switching accounts");
        }
        put(db, account, "credentials", "grant", grant);
        remove(db, DEVICE, "auth", "flow");
        db.execSQL("UPDATE runtime SET account=?, generation=generation+1, change_number=change_number+1 WHERE id=1",
            new Object[]{account});
    }

    void lock(SQLiteDatabase db, Session session, boolean eraseCache, boolean discardPending) throws Exception {
        if (!active(db, session)) return;
        JSONObject grant = get(db, session.account, "credentials", "grant");
        if (grant != null && grant.has("revoke_token")) {
            String id = grant.getString("device_id");
            JSONObject revocation = new JSONObject().put("device_id", id).put("revoke_token", grant.getString("revoke_token"));
            put(db, DEVICE, "revocations", id, revocation);
        }
        clear(db, session.account, "credentials");
        if (eraseCache) {
            db.delete("records", "account=?", new String[]{session.account});
        }
        if (discardPending) {
            db.delete("outbox", "account=?", new String[]{session.account});
        }
        db.execSQL("UPDATE runtime SET account=NULL, generation=generation+1, change_number=change_number+1 WHERE id=1");
    }

    void destroySignedOutKeys(String account) throws Exception {
        transaction(db -> {
            if (account.equals(current(db).account)) return null;
            keys.destroy(compartment(account, "credentials"));
            try (Cursor rows = db.rawQuery(
                "SELECT EXISTS(SELECT 1 FROM outbox WHERE account=?), EXISTS(SELECT 1 FROM records WHERE account=?)",
                new String[]{account, account}
            )) {
                if (rows.moveToFirst() && rows.getInt(0) == 0 && rows.getInt(1) == 0) {
                    keys.destroy(compartment(account, "base"));
                }
            }
            return null;
        });
    }

    Map<String, JSONObject> revocations(SQLiteDatabase db) throws Exception {
        return list(db, DEVICE, "revocations");
    }

    void removeRevocation(SQLiteDatabase db, String id) {
        remove(db, DEVICE, "revocations", id);
    }

    JSONArray queue(SQLiteDatabase db, String account) throws Exception {
        JSONArray operations = new JSONArray();
        try (Cursor rows = db.query("outbox", new String[]{"id", "payload"}, "account=?", new String[]{account},
            null, null, "sequence")) {
            while (rows.moveToNext()) operations.put(open(account, "outbox", rows.getString(0), rows.getBlob(1)));
        }
        return operations;
    }

    void enqueue(SQLiteDatabase db, Session session, JSONObject operation) throws Exception {
        String id = operation.getString("operation_id");
        ContentValues row = new ContentValues();
        row.put("account", session.account);
        row.put("id", id);
        row.put("payload", seal(db, session.account, "outbox", id, operation));
        db.insertOrThrow("outbox", null, row);
        change(db);
    }

    void updateIntent(SQLiteDatabase db, String account, JSONObject operation) throws Exception {
        String id = operation.getString("operation_id");
        ContentValues row = new ContentValues();
        row.put("payload", seal(db, account, "outbox", id, operation));
        if (db.update("outbox", row, "account=? AND id=?", new String[]{account, id}) != 1) {
            throw new IllegalStateException("Pending change is missing");
        }
        change(db);
    }

    void replaceIntent(SQLiteDatabase db, String account, String oldId, JSONObject operation) throws Exception {
        String newId = UUID.randomUUID().toString();
        operation.put("operation_id", newId);
        ContentValues row = new ContentValues();
        row.put("id", newId);
        row.put("payload", seal(db, account, "outbox", newId, operation));
        if (db.update("outbox", row, "account=? AND id=?", new String[]{account, oldId}) != 1) {
            throw new IllegalStateException("Pending change is missing");
        }
        change(db);
    }

    void removeIntent(SQLiteDatabase db, String account, String id) {
        db.delete("outbox", "account=? AND id=?", new String[]{account, id});
        change(db);
    }

    static String entityKey(JSONObject record) throws Exception {
        return record.getString("kind") + ":" + record.getString("id");
    }
}
