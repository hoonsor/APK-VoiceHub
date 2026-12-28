package tw.hoonsor.backup;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * 每日自動備份（hoonsor-kit 模組 android-auto-backup）。
 *
 * 每天把 APP 的備份檔寫到手機的 Documents/HoonsorBackup/&lt;APP&gt;/，再由 Dropsync 同步到 Dropbox。
 * 只用 Android 內建 API（JobScheduler、MediaStore），不需要任何套件、不需要儲存權限；Java 寫成，
 * Kotlin 專案與非 Gradle 專案（build.sh）都能直接放進去。需要 Android 10（API 29）以上。
 *
 * 使用方式：
 * 1. 寫一個 {@link Source} 實作（要有無參數建構子），在 AndroidManifest 的 &lt;application&gt; 裡登記：
 *    &lt;meta-data android:name="tw.hoonsor.backup.SOURCE" android:value="完整類別名稱" /&gt;
 *    同時登記 {@link BackupJobService}（見 README）。
 * 2. 設定頁放開關：{@link #setEnabled}、{@link #isEnabled}、{@link #lastSuccess}、{@link #lastError}、{@link #runNowAsync}。
 * 3. APP 啟動時呼叫 {@link #ensureScheduled}（開著才排，已排好不會重排）。
 *
 * 4.（選用，1.1.0）讓使用者自己選資料夾：設定頁用 ACTION_OPEN_DOCUMENT_TREE 選好後呼叫
 *    {@link #setCustomFolder}（模組會保留永久寫入權限）；傳 null 改回預設的 Documents/HoonsorBackup/&lt;APP&gt;/。
 *    顯示位置用 {@link #folderLabel}。沒選過的 APP 行為完全不變。
 *
 * 5.（選用，1.1.0）要把備份結果記進 APP 的 Log：設定 {@link #logger}（例如 android-logkit 的 HLog）。
 *
 * 6.（1.3.0）{@link #moveFolder}：搬到某資料夾底下的子資料夾並立刻試寫，失敗自動退回；桌面「App 備份位置」
 *    透過 {@link BackupTriggerProvider} 的 setFolder 呼叫它，一次改好多個 APP。
 *
 * 規則：內容和上一次完全一樣就不另存一份（不會讓 Dropbox 塞滿相同檔案）；超過 {@link #KEEP_DAYS} 天的刪掉，
 * 但至少留最新 {@link #KEEP_MIN} 份、最多留 {@link #KEEP} 份。1.4.0：上一份檔案被刪掉時，內容沒變也會重存。
 * 金鑰（API key、Keystore 加密的資料）不要放進備份：換手機後本來就解不開，也不該離開手機。
 */
public final class AutoBackup {
    private AutoBackup() {}

    /** 每個 APP 實作一個：把備份內容寫進 out（通常是 zip 或 json） */
    public interface Source {
        /** 檔名前綴，只用英數字與 -，例如 "HoonsorAlarm"；資料夾也用這個名稱 */
        String appName();
        /** 副檔名，不含點，例如 "zip"、"json" */
        String extension();
        /** MIME，例如 "application/zip" */
        String mimeType();
        /** 在背景執行緒呼叫；丟出例外就算這次失敗 */
        void write(Context context, OutputStream out) throws Exception;
    }

    /** 備份過程的紀錄輸出（1.1.0）；APP 設定後，排程觸發、成功、略過、失敗都會呼叫 */
    public interface Logger { void log(String msg); }

    public static volatile Logger logger;

    static void log(String msg) {
        Logger l = logger;
        if (l != null) {
            try { l.log(msg); } catch (Throwable ignored) { }
        }
    }

    /** 最多留幾份 */
    public static final int KEEP = 7;
    /** 1.4.0：超過幾天的舊備份要刪（依檔名的日期） */
    public static final int KEEP_DAYS = 7;
    /** 1.4.0：不管多舊都至少留最新幾份（很少改資料的 APP 才不會一份都不剩） */
    public static final int KEEP_MIN = 3;
    /** 1.4.0：設定頁說明清除規則用的文字 */
    public static final String KEEP_RULE = "超過 " + KEEP_DAYS + " 天自動刪、至少留最新 " + KEEP_MIN + " 份";
    public static final String ROOT = "Documents/HoonsorBackup/";
    static final int JOB_ID = 0x4B4B0001;
    private static final String PREFS = "hoonsor_autobackup";
    private static final String META_SOURCE = "tw.hoonsor.backup.SOURCE";

    // ---------------- 設定 ----------------

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 預設開啟：新安裝的 APP 不用設定就會每天備份 */
    public static boolean isEnabled(Context c) {
        return prefs(c).getBoolean("enabled", true);
    }

    public static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean("enabled", on).apply();
        if (on) schedule(c, true); else cancel(c);
    }

    /** 上次成功的時間（毫秒）；沒有成功過回 0 */
    public static long lastSuccess(Context c) {
        return prefs(c).getLong("lastSuccess", 0L);
    }

    /** 上次失敗的原因；上次成功就回 null */
    public static String lastError(Context c) {
        return prefs(c).getString("lastError", null);
    }

    /** 使用者自選的資料夾（SAF 樹狀 Uri）；沒選過回 null，用預設的 Documents/HoonsorBackup/&lt;APP&gt;/ */
    public static Uri customFolder(Context c) {
        String u = prefs(c).getString("folderUri", null);
        return u == null ? null : Uri.parse(u);
    }

    /**
     * 改備份資料夾。tree 來自 ACTION_OPEN_DOCUMENT_TREE；null＝改回預設。
     * 換資料夾後下一次備份一定寫一份新的（不因內容沒變就略過），新資料夾才會有檔案。
     */
    public static void setCustomFolder(Context c, Uri tree) {
        log(tree == null ? "備份資料夾改回預設" : "備份資料夾改成 " + treeLabel(DocumentsContract.getTreeDocumentId(tree)));
        ContentResolver cr = c.getContentResolver();
        Uri old = customFolder(c);
        if (tree != null) cr.takePersistableUriPermission(tree, RW);
        if (old != null && !old.equals(tree)) {
            try { cr.releasePersistableUriPermission(old, RW); } catch (Exception ignored) { }
        }
        SharedPreferences.Editor e = prefs(c).edit().remove("lastHash").remove("lastFile").remove("folderDoc");
        if (tree == null) e.remove("folderUri"); else e.putString("folderUri", tree.toString());
        e.apply();
    }

    private static final int RW = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION | android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION;

    /**
     * 1.3.0：搬到別的資料夾並立刻備份一份確認寫得進去；寫不進去就退回原本的設定。回傳 null＝成功，否則是錯誤訊息。
     * tree＝null 改回預設資料夾；sub 不是空的就放進 tree 底下這個名稱的子資料夾（沒有就建立），
     * 例如桌面統一改位置時傳 APP 名稱，每個 APP 各一個子資料夾。
     * tree 可以是別的 App（同簽章的桌面）用 grantUriPermission 帶 FLAG_GRANT_PERSISTABLE_URI_PERMISSION 轉交的權限。
     * 會等備份做完，要在背景執行緒呼叫。
     */
    public static synchronized String moveFolder(Context c, Uri tree, String sub) {
        Context app = c.getApplicationContext();
        ContentResolver cr = app.getContentResolver();
        SharedPreferences p = prefs(app);
        String oldUri = p.getString("folderUri", null);
        String oldDoc = p.getString("folderDoc", null);
        boolean tookNew = false;
        try {
            if (Build.VERSION.SDK_INT < 29) throw new IllegalStateException("需要 Android 10 以上");
            String doc = null;
            if (tree != null) {
                if (!tree.toString().equals(oldUri)) {
                    cr.takePersistableUriPermission(tree, RW);
                    tookNew = true;
                }
                if (sub != null && !sub.trim().isEmpty()) doc = findOrCreateDir(cr, tree, DocumentsContract.getTreeDocumentId(tree), sub.trim());
            }
            SharedPreferences.Editor e = p.edit().remove("lastHash").remove("lastFile");
            if (tree == null) e.remove("folderUri"); else e.putString("folderUri", tree.toString());
            if (doc == null) e.remove("folderDoc"); else e.putString("folderDoc", doc);
            e.commit();
        } catch (Throwable t) {
            if (tookNew) {
                try { cr.releasePersistableUriPermission(tree, RW); } catch (Exception ignored) { }
            }
            String msg = t instanceof SecurityException ? "沒有這個資料夾的權限（要由桌面轉交）" : (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
            log("改備份資料夾失敗：" + t);
            return msg;
        }
        String err = runOnce(app, true);
        if (err != null) {
            SharedPreferences.Editor e = p.edit().remove("lastHash").remove("lastFile");
            if (oldUri == null) e.remove("folderUri"); else e.putString("folderUri", oldUri);
            if (oldDoc == null) e.remove("folderDoc"); else e.putString("folderDoc", oldDoc);
            e.commit();
            if (tookNew) {
                try { cr.releasePersistableUriPermission(tree, RW); } catch (Exception ignored) { }
            }
            log("新資料夾寫不進去，退回原本的設定：" + err);
            return err;
        }
        if (oldUri != null && (tree == null || !tree.toString().equals(oldUri))) {
            try { cr.releasePersistableUriPermission(Uri.parse(oldUri), RW); } catch (Exception ignored) { }
        }
        String where;
        try { where = folderLabel(app, loadSource(app)); } catch (Throwable t) { where = String.valueOf(tree); }
        log("備份資料夾改成 " + where);
        return null;
    }

    /** parent 底下找名稱是 name 的資料夾，沒有就建一個；回傳它的 document id */
    private static String findOrCreateDir(ContentResolver cr, Uri tree, String parentDoc, String name) throws Exception {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDoc);
        try (Cursor cur = cr.query(children, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            if (cur != null) {
                while (cur.moveToNext()) {
                    if (name.equals(cur.getString(1)) && DocumentsContract.Document.MIME_TYPE_DIR.equals(cur.getString(2))) return cur.getString(0);
                }
            }
        }
        Uri dir = DocumentsContract.createDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, parentDoc),
                DocumentsContract.Document.MIME_TYPE_DIR, name);
        if (dir == null) throw new IllegalStateException("無法建立資料夾「" + name + "」");
        return DocumentsContract.getDocumentId(dir);
    }

    /** 1.3.0：實際寫入的資料夾（自選資料夾本身，或 moveFolder 建的子資料夾）的 document id */
    static String dirDoc(Context c, Uri tree) {
        String d = prefs(c).getString("folderDoc", null);
        return d == null ? DocumentsContract.getTreeDocumentId(tree) : d;
    }

    /** 設定頁顯示的位置：自選資料夾顯示「內部儲存空間/路徑/」，否則是預設資料夾 */
    public static String folderLabel(Context c, Source s) {
        Uri tree = customFolder(c);
        return tree == null ? folder(s) : treeLabel(dirDoc(c, tree));
    }

    /** "primary:Dropbox/備份" → "內部儲存空間/Dropbox/備份/"（純邏輯，有測試） */
    public static String treeLabel(String treeDocId) {
        if (treeDocId == null) return "";
        int i = treeDocId.indexOf(':');
        String vol = i < 0 ? "" : treeDocId.substring(0, i);
        String path = i < 0 ? treeDocId : treeDocId.substring(i + 1);
        String root = vol.equals("primary") ? "內部儲存空間" : vol;
        String out = path.isEmpty() ? root : (root.isEmpty() ? path : root + "/" + path);
        return out.endsWith("/") ? out : out + "/";
    }

    /** 上次寫出的檔名（內容沒變時是沿用的那一份） */
    public static String lastFile(Context c) {
        return prefs(c).getString("lastFile", null);
    }

    /** 給設定頁顯示的一行狀態 */
    public static String statusText(Context c) {
        if (Build.VERSION.SDK_INT < 29) return "需要 Android 10 以上才能自動備份";
        if (!isEnabled(c)) return "自動備份已關閉";
        String err = lastError(c);
        long ok = lastSuccess(c);
        String when = ok == 0 ? "還沒備份過" : "上次備份：" + new SimpleDateFormat("M/d HH:mm", Locale.TAIWAN).format(new Date(ok));
        return err == null ? when : when + "；上次失敗：" + err;
    }

    /** 資料夾在手機上的位置，給設定頁說明用 */
    public static String folder(Source s) {
        return ROOT + s.appName() + "/";
    }

    // ---------------- 排程 ----------------

    /** APP 啟動時呼叫：開著而且還沒排就排一個每日工作 */
    public static void ensureScheduled(Context c) {
        if (isEnabled(c)) schedule(c, false);
    }

    static void schedule(Context c, boolean replace) {
        if (Build.VERSION.SDK_INT < 29) return;
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js == null) return;
        if (!replace && js.getPendingJob(JOB_ID) != null) return;
        JobInfo.Builder b = new JobInfo.Builder(JOB_ID, new ComponentName(c, BackupJobService.class))
                .setPeriodic(TimeUnit.DAYS.toMillis(1), TimeUnit.HOURS.toMillis(6))
                .setRequiresBatteryNotLow(true);
        if (c.checkSelfPermission(android.Manifest.permission.RECEIVE_BOOT_COMPLETED) == PackageManager.PERMISSION_GRANTED) {
            b.setPersisted(true);
        }
        js.schedule(b.build());
    }

    static void cancel(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js != null) js.cancel(JOB_ID);
    }

    /** 「立即備份」按鈕：背景執行，done 在背景執行緒回呼（null＝成功，否則是錯誤訊息） */
    public static void runNowAsync(Context c, final Callback done) {
        final Context app = c.getApplicationContext();
        // 不用 lambda：非 Gradle 專案用 javac -bootclasspath android.jar 編譯時沒有 LambdaMetafactory
        new Thread(new Runnable() {
            @Override public void run() {
                log("手動立即備份");
                String err = runOnce(app, true);
                if (done != null) done.onDone(err);
            }
        }, "auto-backup").start();
    }

    public interface Callback { void onDone(String errorOrNull); }

    // ---------------- 執行 ----------------

    /** 執行一次備份；回傳 null 表示成功（含內容沒變而沿用），否則是錯誤訊息。force＝內容沒變也另存一份 */
    public static synchronized String runOnce(Context c, boolean force) {
        Context app = c.getApplicationContext();
        File tmp = null;
        try {
            if (Build.VERSION.SDK_INT < 29) throw new IllegalStateException("需要 Android 10 以上");
            Source s = loadSource(app);
            tmp = new File(app.getCacheDir(), "auto-backup.tmp");
            try (OutputStream out = new FileOutputStream(tmp)) {
                s.write(app, out);
            }
            if (tmp.length() == 0) throw new IllegalStateException("備份內容是空的");
            String hash = sha256(tmp);
            SharedPreferences p = prefs(app);
            Uri tree = customFolder(app);
            String last = p.getString("lastFile", null);
            boolean same = !force && last != null && hash.equals(p.getString("lastHash", ""));
            if (same && lastFileExists(app)) {
                p.edit().putLong("lastSuccess", System.currentTimeMillis()).putBoolean("lastWrote", false).remove("lastError").apply();
                log("內容沒變，沿用 " + last);
                if (tree == null) prune(app, s); else pruneTree(app, tree, s);
                return null;
            }
            if (same) log("上次的備份檔 " + last + " 不見了，重新存一份");
            String name = fileName(s.appName(), s.extension(), new Date());
            if (tree == null) {
                name = insert(app, s, folder(s), name, tmp);
                prune(app, s);
            } else {
                name = insertTree(app, tree, s, name, tmp);
                pruneTree(app, tree, s);
            }
            p.edit().putLong("lastSuccess", System.currentTimeMillis()).putString("lastHash", hash)
                    .putString("lastFile", name).putBoolean("lastWrote", true).remove("lastError").apply();
            log("已備份 " + name + "（" + tmp.length() + " bytes，" + (tree == null ? ROOT + s.appName() + "/" : "自選資料夾") + "）");
            return null;
        } catch (Throwable t) {
            String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            prefs(app).edit().putString("lastError", msg).apply();
            log("備份失敗：" + t);
            return msg;
        } finally {
            if (tmp != null) //noinspection ResultOfMethodCallIgnored
                tmp.delete();
        }
    }

    static Source loadSource(Context c) throws Exception {
        ApplicationInfo ai = c.getPackageManager().getApplicationInfo(c.getPackageName(), PackageManager.GET_META_DATA);
        Bundle meta = ai.metaData;
        String cls = meta == null ? null : meta.getString(META_SOURCE);
        if (cls == null) throw new IllegalStateException("AndroidManifest 沒有登記 " + META_SOURCE);
        if (cls.startsWith(".")) cls = c.getPackageName() + cls;
        return (Source) Class.forName(cls).getDeclaredConstructor().newInstance();
    }

    private static Uri collection() {
        return MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
    }

    /** 用 MediaStore 寫到 dir（例如 Documents/HoonsorBackup/App/；資料夾不在會自動建立），回傳實際檔名 */
    private static String insert(Context c, Source s, String dir, String name, File tmp) throws Exception {
        ContentResolver cr = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, s.mimeType());
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, dir);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = cr.insert(collection(), v);
        if (uri == null) throw new IllegalStateException("無法在 " + dir + " 建立檔案");
        try (OutputStream out = cr.openOutputStream(uri); InputStream in = new FileInputStream(tmp)) {
            if (out == null) throw new IllegalStateException("無法寫入備份檔");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (Exception e) {
            cr.delete(uri, null, null);
            throw e;
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        cr.update(uri, done, null, null);
        return displayName(cr, uri, MediaStore.MediaColumns.DISPLAY_NAME, name);
    }

    /** 系統可能改檔名（同名加 (1)），記實際的檔名；查不到就用原本要的名稱 */
    private static String displayName(ContentResolver cr, Uri uri, String column, String fallback) {
        try (Cursor cur = cr.query(uri, new String[]{column}, null, null, null)) {
            if (cur != null && cur.moveToFirst() && cur.getString(0) != null) return cur.getString(0);
        } catch (Exception ignored) { }
        return fallback;
    }

    /** 1.4.0：上次寫出的備份檔還在不在（被清空、被同步軟體刪掉時是 false） */
    public static boolean lastFileExists(Context c) {
        if (Build.VERSION.SDK_INT < 29) return false;
        String name = lastFile(c);
        if (name == null) return false;
        ContentResolver cr = c.getContentResolver();
        Uri tree = customFolder(c);
        try {
            if (tree != null) {
                Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirDoc(c, tree));
                try (Cursor cur = cr.query(children, new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                    while (cur != null && cur.moveToNext()) if (name.equals(cur.getString(0))) return true;
                }
                return false;
            }
            Uri file = null;
            try (Cursor cur = cr.query(collection(), new String[]{MediaStore.MediaColumns._ID},
                    MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                    new String[]{folder(loadSource(c)), name}, null)) {
                if (cur != null && cur.moveToFirst()) file = ContentUris.withAppendedId(collection(), cur.getLong(0));
            }
            if (file == null) return false;
            // 資料庫有紀錄不代表檔案還在，實際打開一次
            try (android.os.ParcelFileDescriptor fd = cr.openFileDescriptor(file, "r")) { return fd != null; }
        } catch (Exception e) {
            return false;
        }
    }

    /** 1.4.0：最近一次成功是真的寫了新檔（true），還是內容沒變沿用上一份（false） */
    public static boolean lastWrote(Context c) {
        return prefs(c).getBoolean("lastWrote", false);
    }

    private static boolean docExists(ContentResolver cr, Uri tree, String doc) {
        try (Cursor cur = cr.query(DocumentsContract.buildDocumentUriUsingTree(tree, doc),
                new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID}, null, null, null)) {
            return cur != null && cur.moveToFirst();
        } catch (SecurityException e) {
            return true;   // 沒權限不是「不見了」，讓後面的寫入回報權限問題
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 內部儲存空間 Documents／Download 底下的資料夾 → MediaStore 的相對路徑（可以不靠 SAF 重建）；其他位置回 null。
     * "primary:Documents/HoonsorBackup/VoiceHub" → "Documents/HoonsorBackup/VoiceHub/"（純邏輯，有測試）
     */
    public static String mediaPath(String docId) {
        if (docId == null || !docId.startsWith("primary:")) return null;
        String path = docId.substring("primary:".length());
        while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        boolean ok = path.equals("Documents") || path.startsWith("Documents/") || path.equals("Download") || path.startsWith("Download/");
        return ok ? path + "/" : null;
    }

    /** 寫到使用者自選的資料夾（SAF），回傳實際檔名。1.4.0：資料夾被刪掉時先重建 */
    private static String insertTree(Context c, Uri tree, Source s, String name, File tmp) throws Exception {
        ContentResolver cr = c.getContentResolver();
        String dir = dirDoc(c, tree);
        if (!docExists(cr, tree, dir)) {
            String root = DocumentsContract.getTreeDocumentId(tree);
            if (!dir.equals(root) && docExists(cr, tree, root)) {
                String made = findOrCreateDir(cr, tree, root, dir.substring(Math.max(dir.lastIndexOf('/'), dir.lastIndexOf(':')) + 1));
                prefs(c).edit().putString("folderDoc", made).commit();
                log("備份資料夾不見了，已重建 " + treeLabel(made));
            } else {
                // 選的資料夾本身被刪：SAF 沒有上一層的權限，改由 MediaStore 在同一個位置重建，之後 SAF 權限照樣能用
                String path = mediaPath(dir);
                if (path == null) throw new IllegalStateException("備份資料夾「" + folderLabel(c, s) + "」不見了，請重新選資料夾或改回預設");
                log("備份資料夾不見了，重建 " + path);
                return insert(c, s, path, name, tmp);
            }
        }
        Uri doc;
        try {
            doc = DocumentsContract.createDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, dirDoc(c, tree)), s.mimeType(), name);
        } catch (SecurityException e) {
            throw new IllegalStateException("沒有寫入「" + folderLabel(c, s) + "」的權限，請重新選資料夾或改回預設");
        }
        if (doc == null) throw new IllegalStateException("無法在「" + folderLabel(c, s) + "」建立檔案（資料夾被刪除或移動了？）");
        try (OutputStream out = cr.openOutputStream(doc, "w"); InputStream in = new FileInputStream(tmp)) {
            if (out == null) throw new IllegalStateException("無法寫入備份檔");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (Exception e) {
            try { DocumentsContract.deleteDocument(cr, doc); } catch (Exception ignored) { }
            throw e;
        }
        return displayName(cr, doc, DocumentsContract.Document.COLUMN_DISPLAY_NAME, name);
    }

    /** 自選資料夾裡同樣只刪這個 APP 的舊備份（檔名符合格式才碰），規則見 {@link #expired} */
    private static void pruneTree(Context c, Uri tree, Source s) {
        ContentResolver cr = c.getContentResolver();
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirDoc(c, tree));
        List<String> names = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        try (Cursor cur = cr.query(children, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (cur == null) return;
            while (cur.moveToNext()) {
                ids.add(cur.getString(0));
                names.add(cur.getString(1));
            }
        } catch (Exception ignored) {
            return;
        }
        for (String old : expired(names, s.appName(), s.extension(), new Date())) {
            try {
                DocumentsContract.deleteDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, ids.get(names.indexOf(old))));
            } catch (Exception ignored) {
                // 刪不掉就留著，不影響這次備份
            }
        }
    }

    /** 只刪這個 APP 自己寫的、檔名符合格式的舊備份，規則見 {@link #expired} */
    private static void prune(Context c, Source s) {
        ContentResolver cr = c.getContentResolver();
        List<String> names = new ArrayList<>();
        List<Long> ids = new ArrayList<>();
        String sel = MediaStore.MediaColumns.RELATIVE_PATH + "=?";
        try (Cursor cur = cr.query(collection(), new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME},
                sel, new String[]{folder(s)}, null)) {
            if (cur == null) return;
            while (cur.moveToNext()) {
                ids.add(cur.getLong(0));
                names.add(cur.getString(1));
            }
        } catch (Exception ignored) {
            return;
        }
        for (String old : expired(names, s.appName(), s.extension(), new Date())) {
            int i = names.indexOf(old);
            try {
                cr.delete(ContentUris.withAppendedId(collection(), ids.get(i)), null, null);
            } catch (Exception ignored) {
                // 別的安裝寫的檔案刪不掉，留著不影響
            }
        }
    }

    // ---------------- 純邏輯（有 JVM 測試） ----------------

    /** HoonsorAlarm-20261110-0930.zip */
    public static String fileName(String app, String ext, Date when) {
        return app + "-" + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(when) + "." + ext;
    }

    /** 這個 APP 的備份檔名（其他檔案不碰） */
    public static boolean isBackupName(String name, String app, String ext) {
        return name != null && name.matches(java.util.regex.Pattern.quote(app) + "-\\d{8}-\\d{4}(\\(\\d+\\)| \\(\\d+\\))?\\." + java.util.regex.Pattern.quote(ext));
    }

    /** 要刪掉的舊檔：只看符合格式的檔名，依檔名（就是時間）新到舊排序，超過 keep 份的刪掉 */
    public static List<String> toDelete(List<String> names, String app, String ext, int keep) {
        List<String> mine = new ArrayList<>();
        for (String n : names) if (isBackupName(n, app, ext)) mine.add(n);
        Collections.sort(mine, Collections.reverseOrder());
        return mine.size() <= keep ? new ArrayList<>() : new ArrayList<>(mine.subList(keep, mine.size()));
    }

    /**
     * 1.4.0 清除規則：依檔名新到舊排序，最新 KEEP_MIN 份一定留；第 KEEP 份以後的刪；中間的超過 KEEP_DAYS 天才刪。
     */
    public static List<String> expired(List<String> names, String app, String ext, Date now) {
        List<String> mine = new ArrayList<>();
        for (String n : names) if (isBackupName(n, app, ext)) mine.add(n);
        Collections.sort(mine, Collections.reverseOrder());
        String cutoff = fileName(app, ext, new Date(now.getTime() - TimeUnit.DAYS.toMillis(KEEP_DAYS)));
        int stamp = app.length() + 1;
        List<String> out = new ArrayList<>();
        for (int i = KEEP_MIN; i < mine.size(); i++) {
            // 只比 yyyyMMdd-HHmm 那 13 個字
            boolean old = mine.get(i).substring(stamp, stamp + 13).compareTo(cutoff.substring(stamp, stamp + 13)) < 0;
            if (i >= KEEP || old) out.add(mine.get(i));
        }
        return out;
    }

    static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
