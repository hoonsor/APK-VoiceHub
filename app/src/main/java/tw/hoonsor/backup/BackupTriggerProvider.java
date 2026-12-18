package tw.hoonsor.backup;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

/**
 * 1.2.0：讓倬自己的其他 App（同一把簽章，例如桌面的儀表板）叫這個 App「立即備份」或回報備份狀態。
 *
 * Manifest（application 裡）：
 * <pre>
 * &lt;provider android:name="tw.hoonsor.backup.BackupTriggerProvider"
 *     android:authorities="${applicationId}.hoonsorbackup"
 *     android:exported="true" android:permission="tw.hoonsor.permission.AGENT"&gt;
 *     &lt;intent-filter&gt;&lt;action android:name="tw.hoonsor.backup.TRIGGER" /&gt;&lt;/intent-filter&gt;
 * &lt;/provider&gt;
 * </pre>
 * tw.hoonsor.permission.AGENT 是 signature 權限（有 Agent API 的 App 已經宣告；沒有的要照 README 宣告）。
 *
 * 用 ContentResolver.call(content://authority, 方法, null, extras)：
 * <ul>
 *   <li>status：回傳狀態，不備份</li>
 *   <li>run：同步跑一次 {@link AutoBackup#runOnce}（extras 的 force＝true 時內容沒變也另存），再回傳狀態</li>
 * </ul>
 * 回傳的 Bundle：api、ok、error（失敗時）、app、enabled、lastSuccess（毫秒，0＝沒備份過）、lastError、lastFile。
 * 會等備份做完才回傳（幾秒），呼叫端要在背景執行緒呼叫。
 */
public class BackupTriggerProvider extends ContentProvider {
    public static final String ACTION = "tw.hoonsor.backup.TRIGGER";
    public static final String PERMISSION = "tw.hoonsor.permission.AGENT";
    public static final String METHOD_STATUS = "status";
    public static final String METHOD_RUN = "run";
    public static final int API = 1;

    @Override public boolean onCreate() { return true; }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context c = getContext();
        Bundle b = new Bundle();
        b.putInt("api", API);
        if (c == null) {
            b.putBoolean("ok", false);
            b.putString("error", "App 還沒準備好");
            return b;
        }
        // 系統在別的 App 連上這個 provider 時已經檢查過權限，這裡再擋一次（同一個 App 自己呼叫也算有權限）
        if (c.checkCallingOrSelfPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            b.putBoolean("ok", false);
            b.putString("error", "沒有權限（簽章不同）");
            return b;
        }
        if (METHOD_RUN.equals(method)) {
            boolean force = extras != null && extras.getBoolean("force", false);
            AutoBackup.log("其他 App 要求立即備份（" + (getCallingPackage() == null ? "本機" : getCallingPackage()) + "）");
            String err = AutoBackup.runOnce(c, force);
            b.putBoolean("ok", err == null);
            if (err != null) b.putString("error", err);
        } else if (METHOD_STATUS.equals(method)) {
            b.putBoolean("ok", true);
        } else {
            b.putBoolean("ok", false);
            b.putString("error", "不支援的方法：" + method);
            return b;
        }
        try {
            b.putString("app", AutoBackup.loadSource(c).appName());
        } catch (Throwable t) {
            b.putString("app", c.getPackageName());
        }
        b.putBoolean("enabled", AutoBackup.isEnabled(c));
        b.putLong("lastSuccess", AutoBackup.lastSuccess(c));
        String le = AutoBackup.lastError(c);
        if (le != null) b.putString("lastError", le);
        String lf = AutoBackup.lastFile(c);
        if (lf != null) b.putString("lastFile", lf);
        return b;
    }

    @Override public Cursor query(Uri uri, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues v) { return null; }
    @Override public int delete(Uri uri, String s, String[] a) { return 0; }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
}
