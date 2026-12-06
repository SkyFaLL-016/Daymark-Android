package dev.runsat.daymark;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * Accesses the target APK's package-private implementation from the test APK.
 * Android may use separate class loaders for the two APKs, even when the
 * source files have the same Java package. This adapter ships only in androidTest.
 */
final class InstrumentationAccess {
    private static final String PREFIX = "dev.runsat.daymark.";

    private static ClassLoader targetLoader() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext().getClassLoader();
    }

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(PREFIX + name, false, targetLoader());
    }

    private static Exception targetException(InvocationTargetException wrapper) {
        Throwable cause = wrapper.getCause();
        if (cause instanceof Error) throw (Error) cause;
        return cause instanceof Exception ? (Exception) cause : wrapper;
    }

    private static Object construct(String name, Class<?>[] parameters, Object... arguments) throws Exception {
        Constructor<?> constructor = type(name).getDeclaredConstructor(parameters);
        constructor.setAccessible(true);
        try {
            return constructor.newInstance(arguments);
        } catch (InvocationTargetException wrapper) {
            throw targetException(wrapper);
        }
    }

    private static Object invoke(Class<?> owner, Object receiver, String name, Class<?>[] parameters, Object... arguments)
        throws Exception {
        Method method = owner.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        try {
            return method.invoke(receiver, arguments);
        } catch (InvocationTargetException wrapper) {
            throw targetException(wrapper);
        }
    }

    private static Object field(Object receiver, String name) throws Exception {
        Field field = receiver.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(receiver);
    }

    static void scheduleSync(Context context) throws Exception {
        invoke(type("DaymarkSyncWorker"), null, "schedule", new Class<?>[]{Context.class}, context);
    }

    static final class MobileClient {
        static final String ORIGIN = BuildConfig.DAYMARK_ORIGIN;

        JSONObject request(String path, JSONObject payload, String token) throws Exception {
            Object client = construct("MobileClient", new Class<?>[0]);
            return (JSONObject) invoke(client.getClass(), client, "request",
                new Class<?>[]{String.class, JSONObject.class, String.class}, path, payload, token);
        }
    }

    static final class OfflineStore implements AutoCloseable {
        private final Object target;

        OfflineStore(Context context, String name) throws Exception {
            this(construct("OfflineStore", new Class<?>[]{Context.class, String.class}, context, name));
        }

        private OfflineStore(Object target) {
            this.target = target;
        }

        static OfflineStore get(Context context) throws Exception {
            return new OfflineStore(invoke(type("OfflineStore"), null, "get", new Class<?>[]{Context.class}, context));
        }

        interface Transaction<T> {
            T run(SQLiteDatabase db) throws Exception;
        }

        @SuppressWarnings("unchecked")
        <T> T transaction(Transaction<T> action) throws Exception {
            Class<?> transactionType = type("OfflineStore$Transaction");
            Object proxy = Proxy.newProxyInstance(transactionType.getClassLoader(), new Class<?>[]{transactionType},
                (ignored, method, arguments) -> action.run((SQLiteDatabase) arguments[0]));
            return (T) call("transaction", new Class<?>[]{transactionType}, proxy);
        }

        private Object call(String name, Class<?>[] parameters, Object... arguments) throws Exception {
            return invoke(target.getClass(), target, name, parameters, arguments);
        }

        Session current(SQLiteDatabase db) throws Exception {
            return new Session(call("current", new Class<?>[]{SQLiteDatabase.class}, db));
        }

        boolean active(SQLiteDatabase db, Session session) throws Exception {
            return (boolean) call("active", new Class<?>[]{SQLiteDatabase.class, session.target.getClass()}, db, session.target);
        }

        void activate(SQLiteDatabase db, JSONObject grant) throws Exception {
            call("activate", new Class<?>[]{SQLiteDatabase.class, JSONObject.class}, db, grant);
        }

        JSONObject get(SQLiteDatabase db, String account, String bucket, String id) throws Exception {
            return (JSONObject) call("get", new Class<?>[]{SQLiteDatabase.class, String.class, String.class, String.class},
                db, account, bucket, id);
        }

        void put(SQLiteDatabase db, String account, String bucket, String id, JSONObject value) throws Exception {
            call("put", new Class<?>[]{SQLiteDatabase.class, String.class, String.class, String.class, JSONObject.class},
                db, account, bucket, id, value);
        }

        void lock(SQLiteDatabase db, Session session, boolean eraseCache, boolean discardPending) throws Exception {
            call("lock", new Class<?>[]{SQLiteDatabase.class, session.target.getClass(), boolean.class, boolean.class},
                db, session.target, eraseCache, discardPending);
        }

        void destroySignedOutKeys(String account) throws Exception {
            call("destroySignedOutKeys", new Class<?>[]{String.class}, account);
        }

        JSONArray queue(SQLiteDatabase db, String account) throws Exception {
            return (JSONArray) call("queue", new Class<?>[]{SQLiteDatabase.class, String.class}, db, account);
        }

        @Override public void close() {
            ((SQLiteOpenHelper) target).close();
        }

        static final class Session {
            private final Object target;
            final String account;
            final long generation;

            private Session(Object target) throws Exception {
                this.target = target;
                account = (String) field(target, "account");
                generation = (long) field(target, "generation");
            }
        }
    }

    static final class OfflineWorkspace {
        private final Object target;

        OfflineWorkspace(OfflineStore store) throws Exception {
            target = construct("OfflineWorkspace", new Class<?>[]{store.target.getClass()}, store.target);
        }

        private Object call(String name, Class<?>[] parameters, Object... arguments) throws Exception {
            return invoke(target.getClass(), target, name, parameters, arguments);
        }

        JSONObject snapshot() throws Exception {
            return (JSONObject) call("snapshot", new Class<?>[0]);
        }

        void edit(long generation, String kind, String id, String action, JSONObject patch, JSONObject renderedFields)
            throws Exception {
            call("edit", new Class<?>[]{long.class, String.class, String.class, String.class, JSONObject.class, JSONObject.class},
                generation, kind, id, action, patch, renderedFields);
        }

        void resolve(long generation, String id, String resolution, long revision) throws Exception {
            call("resolve", new Class<?>[]{long.class, String.class, String.class, long.class}, generation, id, resolution, revision);
        }

        void bootstrapPage(SQLiteDatabase db, OfflineStore.Session session, JSONObject page, boolean first) throws Exception {
            call("bootstrapPage", new Class<?>[]{SQLiteDatabase.class, session.target.getClass(), JSONObject.class, boolean.class},
                db, session.target, page, first);
        }

        void changes(SQLiteDatabase db, OfflineStore.Session session, JSONObject page) throws Exception {
            call("changes", new Class<?>[]{SQLiteDatabase.class, session.target.getClass(), JSONObject.class}, db, session.target, page);
        }

        void syncStatus(SQLiteDatabase db, OfflineStore.Session session, String status, long retryAt) throws Exception {
            call("syncStatus", new Class<?>[]{SQLiteDatabase.class, session.target.getClass(), String.class, long.class},
                db, session.target, status, retryAt);
        }
    }

    static final class SyncCoordinator {
        private final Object target;

        SyncCoordinator(OfflineStore store) throws Exception {
            target = construct("SyncCoordinator", new Class<?>[]{store.target.getClass()}, store.target);
        }

        boolean run(int attempt) throws Exception {
            return (boolean) invoke(target.getClass(), target, "run", new Class<?>[]{int.class}, attempt);
        }
    }
}
