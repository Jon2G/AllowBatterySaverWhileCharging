import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;

public class UpdateLspdApkPath {
    public static void main(String[] args) {
        if (args.length < 3) {
            System.err.println("usage: UpdateLspdApkPath <db> <pkg> <apkPath>");
            System.exit(2);
        }
        String dbPath = args[0];
        String pkg = args[1];
        String apk = args[2];
        SQLiteDatabase db = SQLiteDatabase.openDatabase(
                dbPath, null, SQLiteDatabase.OPEN_READWRITE);
        try {
            SQLiteStatement st = db.compileStatement(
                    "UPDATE modules SET apk_path=? WHERE module_pkg_name=?");
            st.bindString(1, apk);
            st.bindString(2, pkg);
            int n = st.executeUpdateDelete();
            if (n == 0) {
                st = db.compileStatement(
                        "INSERT INTO modules(module_pkg_name, apk_path) VALUES (?, ?)");
                st.bindString(1, pkg);
                st.bindString(2, apk);
                st.executeInsert();
            }
            // ensure enabled + scopes
            db.execSQL(
                    "INSERT OR REPLACE INTO modules_state(module_pkg_name, user_id, enabled, scope_request_blocked) VALUES (?, 0, 1, 0)",
                    new Object[]{pkg});
            db.execSQL("DELETE FROM scope WHERE module_pkg_name=?", new Object[]{pkg});
            db.execSQL(
                    "INSERT OR REPLACE INTO scope(module_pkg_name, app_pkg_name, user_id) VALUES (?, 'system', 0)",
                    new Object[]{pkg});
            db.execSQL(
                    "INSERT OR REPLACE INTO scope(module_pkg_name, app_pkg_name, user_id) VALUES (?, 'com.android.settings', 0)",
                    new Object[]{pkg});
            db.execSQL(
                    "INSERT OR REPLACE INTO scope(module_pkg_name, app_pkg_name, user_id) VALUES (?, 'com.android.systemui', 0)",
                    new Object[]{pkg});
            db.execSQL(
                    "INSERT OR REPLACE INTO scope(module_pkg_name, app_pkg_name, user_id) VALUES (?, 'com.google.android.projection.gearhead', 0)",
                    new Object[]{pkg});
            System.out.println("updated " + pkg + " -> " + apk);
        } finally {
            db.close();
        }
    }
}
