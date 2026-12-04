package tw.hoonsor.log;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * 只把 cache/hlog-export/ 裡的匯出檔（檔名符合 HLog.isExportName）唯讀分享給別的 APP。
 * 不用 androidx FileProvider：APK-Photo 沒有 androidx，而且不會跟 APP 原本的 FileProvider 搶 authority。
 *
 * AndroidManifest（&lt;application&gt; 裡）：
 * &lt;provider android:name="tw.hoonsor.log.HLogProvider" android:authorities="${applicationId}.hlog"
 *     android:exported="false" android:grantUriPermissions="true" /&gt;
 * （非 Gradle 專案沒有 ${applicationId}，直接寫套件名＋.hlog）
 */
public class HLogProvider extends ContentProvider {

    public static Uri uriFor(Context c, String name) {
        return new Uri.Builder().scheme("content").authority(c.getPackageName() + ".hlog").appendPath(name).build();
    }

    private File fileFor(Uri uri) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (!HLog.isExportName(name) || uri.getPathSegments().size() != 1) throw new FileNotFoundException("不開放：" + uri);
        File f = new File(new File(getContext().getCacheDir(), HLog.EXPORT_DIR), name);
        if (!f.isFile()) throw new FileNotFoundException("找不到：" + name);
        return f;
    }

    @Override public boolean onCreate() { return true; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (mode != null && !mode.equals("r")) throw new SecurityException("只能讀取");
        return ParcelFileDescriptor.open(fileFor(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File f;
        try { f = fileFor(uri); } catch (FileNotFoundException e) { return null; }
        String[] cols = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        MatrixCursor c = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int k = 0; k < cols.length; k++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[k])) row[k] = f.getName();
            else if (OpenableColumns.SIZE.equals(cols[k])) row[k] = f.length();
        }
        c.addRow(row);
        return c;
    }

    @Override public String getType(Uri uri) { return "text/plain"; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { throw new UnsupportedOperationException(); }
}
