package tw.hoonsor.log;

import android.app.ActivityManager;
import android.app.AlarmManager;
import android.app.ApplicationExitInfo;
import android.app.NotificationManager;
import android.app.usage.UsageStatsManager;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.os.Process;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * APP 內 Log 紀錄與一鍵匯出（hoonsor-kit 模組 android-logkit）。
 *
 * 用途：出問題時倬在設定頁按「匯出 Log」，把一個純文字檔分享或存檔給 AI 排查。
 * - 寫到 APP 私有的 files/hlog/app.log，超過 {@link #MAX_FILE_BYTES} 輪替，最多 {@link #FILES} 個檔（總量約 1 MB）
 * - 每行：時間（含毫秒）、等級、執行緒、標籤、訊息；寫入前遮罩身分證、手機、市話、Email、API key
 * - 自動記：APP 啟動、上次為什麼結束（Android 11+ 的 ApplicationExitInfo：被系統殺、當掉、ANR、低記憶體…）、未捕捉的例外
 * - 匯出檔開頭附 APP 版本、裝置型號、Android 版本、背景限制（電池最佳化、待機分組、精準鬧鐘、通知）
 * - APP 可用 {@link #addSection} 附上自己的段落（例如語音總控的偵測紀錄）
 *
 * 只用 Android 內建 API、Java 寫成、不用 lambda（APK-Photo 的 build.sh 用 javac 直接編）。
 *
 * 使用方式：
 * 1. Application.onCreate（沒有 Application 就在主畫面 onCreate）呼叫 {@link #init(Context, String)}
 * 2. 程式各處 {@code HLog.i("Alarm", "排程 07:00")}、{@code HLog.e("Sync", "失敗", e)}
 * 3. AndroidManifest 登記 {@link HLogProvider}（分享用，見 README）
 * 4. 設定頁：{@link #statusText}、{@link #shareIntent}（分享面板）、{@link #writeReport}（配 ACTION_CREATE_DOCUMENT 存檔）、{@link #clear}
 */
public final class HLog {
    private HLog() {}

    /** 附加到匯出檔的段落 */
    public interface Section {
        String title();
        /** 在背景執行緒呼叫；回傳 null 表示這次不附 */
        String content(Context context);
    }

    public static final long MAX_FILE_BYTES = 256 * 1024;
    public static final int FILES = 4;
    public static final int MAX_MESSAGE = 4000;
    static final String DIR = "hlog";
    static final String EXPORT_DIR = "hlog-export";
    private static final String PREFS = "hoonsor_hlog";
    private static final String TAG = "HLog";

    private static volatile Context app;
    private static volatile String appName = "App";
    private static volatile boolean mirrorToLogcat = true;
    private static final Object LOCK = new Object();
    private static final List<Section> SECTIONS = new ArrayList<>();
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "hlog-writer");
            t.setDaemon(true);
            return t;
        }
    });

    // ---------------- 初始化 ----------------

    /**
     * APP 啟動時呼叫一次（重複呼叫無害）。name：匯出檔名前綴，只用英數字與 -，例如 "VoiceHub"。
     */
    public static void init(Context context, String name) {
        Context c = context.getApplicationContext();
        boolean first = app == null;
        app = c;
        if (name != null && name.matches("[A-Za-z0-9-]+")) appName = name;
        if (!first) return;
        installCrashHandler();
        i(TAG, "APP 啟動：" + versionText(c) + "，行程 " + Process.myPid() + processNameSuffix());
        logNewExitReasons(c);
    }

    /** debug 時方便用 adb logcat 看；預設開。正式版要關掉可在 init 後呼叫 */
    public static void setMirrorToLogcat(boolean on) {
        mirrorToLogcat = on;
    }

    /** 加一個匯出時要附上的段落（同標題只留最後一個） */
    public static void addSection(Section s) {
        synchronized (SECTIONS) {
            for (int k = SECTIONS.size() - 1; k >= 0; k--) {
                if (SECTIONS.get(k).title().equals(s.title())) SECTIONS.remove(k);
            }
            SECTIONS.add(s);
        }
    }

    // ---------------- 寫 Log ----------------

    public static void d(String tag, String msg) { log('D', tag, msg, null); }
    public static void i(String tag, String msg) { log('I', tag, msg, null); }
    public static void w(String tag, String msg) { log('W', tag, msg, null); }
    public static void w(String tag, String msg, Throwable t) { log('W', tag, msg, t); }
    public static void e(String tag, String msg) { log('E', tag, msg, null); }
    public static void e(String tag, String msg, Throwable t) { log('E', tag, msg, t); }

    public static void log(char level, String tag, String msg, Throwable t) {
        final String line = formatLine(System.currentTimeMillis(), level, Thread.currentThread().getName(), tag,
                t == null ? msg : msg + "\n" + stackText(t));
        if (mirrorToLogcat) {
            int p = level == 'E' ? android.util.Log.ERROR : level == 'W' ? android.util.Log.WARN
                    : level == 'D' ? android.util.Log.DEBUG : android.util.Log.INFO;
            try { android.util.Log.println(p, "H/" + tag, line.substring(line.indexOf(": ") + 2)); } catch (Throwable ignored) { }
        }
        if (app == null) return;
        try {
            WRITER.execute(new Runnable() {
                @Override public void run() { append(line); }
            });
        } catch (Throwable ignored) {
            append(line);
        }
    }

    /** 等背景寫入完成（測試、當掉前用） */
    public static void flush() {
        try {
            WRITER.submit(new Runnable() { @Override public void run() { } }).get(2, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Throwable ignored) { }
    }

    private static void append(String line) {
        Context c = app;
        if (c == null) return;
        synchronized (LOCK) {
            try {
                File dir = new File(c.getFilesDir(), DIR);
                if (!dir.isDirectory() && !dir.mkdirs()) return;
                File cur = new File(dir, fileName(0));
                if (cur.length() >= MAX_FILE_BYTES) rotate(dir);
                try (OutputStream out = new FileOutputStream(cur, true)) {
                    out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                }
            } catch (Throwable ignored) {
                // Log 寫不進去不能讓 APP 當掉
            }
        }
    }

    private static void rotate(File dir) {
        new File(dir, fileName(FILES - 1)).delete();
        for (int k = FILES - 2; k >= 0; k--) {
            File f = new File(dir, fileName(k));
            if (f.exists()) f.renameTo(new File(dir, fileName(k + 1)));
        }
    }

    private static void installCrashHandler() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread th, Throwable ex) {
                try {
                    // 直接同步寫，不經背景執行緒：行程馬上就要結束
                    append(formatLine(System.currentTimeMillis(), 'E', th.getName(), "Crash", "APP 當掉（未捕捉的例外）\n" + stackText(ex)));
                } catch (Throwable ignored) { }
                if (prev != null) prev.uncaughtException(th, ex);
            }
        });
    }

    /** Android 11+：把上次啟動以後新增的「行程結束原因」寫進 Log（被系統殺、當掉、ANR、使用者強制停止…） */
    private static void logNewExitReasons(Context c) {
        if (Build.VERSION.SDK_INT < 30) return;
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            List<ApplicationExitInfo> list = am.getHistoricalProcessExitReasons(c.getPackageName(), 0, 10);
            SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            long seen = p.getLong("exitSeen", 0L);
            long newest = seen;
            for (int k = list.size() - 1; k >= 0; k--) {
                ApplicationExitInfo x = list.get(k);
                if (x.getTimestamp() <= seen) continue;
                newest = Math.max(newest, x.getTimestamp());
                char lv = x.getReason() == ApplicationExitInfo.REASON_CRASH || x.getReason() == ApplicationExitInfo.REASON_ANR
                        || x.getReason() == ApplicationExitInfo.REASON_CRASH_NATIVE || x.getReason() == ApplicationExitInfo.REASON_LOW_MEMORY ? 'W' : 'I';
                log(lv, TAG, "上次結束：" + exitText(x), null);
            }
            if (newest != seen) p.edit().putLong("exitSeen", newest).apply();
        } catch (Throwable t) {
            w(TAG, "讀不到結束原因：" + t);
        }
    }

    // ---------------- 匯出 ----------------

    /** 設定頁的一行狀態：目前大小與最早一筆的時間 */
    public static String statusText(Context c) {
        File dir = new File(c.getApplicationContext().getFilesDir(), DIR);
        long total = 0;
        File oldest = null;
        for (int k = 0; k < FILES; k++) {
            File f = new File(dir, fileName(k));
            if (f.exists()) { total += f.length(); oldest = f; }
        }
        if (total == 0) return "還沒有紀錄";
        String first = firstTime(oldest);
        return "目前約 " + sizeText(total) + (first == null ? "" : "，從 " + first + " 開始");
    }

    /** 清除所有 Log（匯出檔一併刪掉） */
    public static void clear(Context c) {
        flush();
        synchronized (LOCK) {
            File dir = new File(c.getApplicationContext().getFilesDir(), DIR);
            for (int k = 0; k < FILES; k++) new File(dir, fileName(k)).delete();
            deleteExports(c);
        }
        i(TAG, "使用者清除了 Log");
    }

    /** 匯出檔名：VoiceHub-log-20261205-0712.txt */
    public static String exportName(Context c) {
        return exportName(appName, new Date());
    }

    /** 把完整報告寫進 out（UTF-8 純文字）；在背景執行緒呼叫。存檔用 ACTION_CREATE_DOCUMENT 拿到的 Uri 開 OutputStream 傳進來 */
    public static void writeReport(Context context, OutputStream out) throws Exception {
        Context c = context.getApplicationContext();
        i(TAG, "匯出 Log");
        flush();
        Writer w = new OutputStreamWriter(out, StandardCharsets.UTF_8);
        w.write(mask(header(c)));
        w.write("\n");
        List<Section> secs;
        synchronized (SECTIONS) { secs = new ArrayList<>(SECTIONS); }
        for (Section s : secs) {
            String body;
            try { body = s.content(c); } catch (Throwable t) { body = "（讀取失敗：" + t + "）"; }
            if (body == null) continue;
            w.write("\n===== " + s.title() + " =====\n");
            w.write(mask(body));
            w.write("\n");
        }
        w.write("\n===== APP Log（舊 → 新） =====\n");
        File dir = new File(c.getFilesDir(), DIR);
        synchronized (LOCK) {
            for (int k = FILES - 1; k >= 0; k--) {
                File f = new File(dir, fileName(k));
                if (!f.exists()) continue;
                try (InputStream in = new FileInputStream(f)) {
                    w.write(readAll(in));
                }
            }
        }
        w.write("\n===== Logcat（本行程，最後 " + LOGCAT_LINES + " 行） =====\n");
        w.write(mask(logcatTail()));
        w.write("\n===== 結束 =====\n");
        w.flush();
    }

    /** 產生匯出檔（cache/hlog-export/），回傳檔案；在背景執行緒呼叫 */
    public static File exportFile(Context context) throws Exception {
        Context c = context.getApplicationContext();
        deleteExports(c);
        File dir = new File(c.getCacheDir(), EXPORT_DIR);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException("無法建立匯出資料夾");
        File f = new File(dir, exportName(c));
        try (OutputStream out = new FileOutputStream(f)) {
            writeReport(c, out);
        }
        return f;
    }

    /**
     * 分享面板（LINE、Gmail、雲端硬碟、存到檔案…）。在背景執行緒呼叫（要產生檔案），
     * 拿到 Intent 後回主執行緒 startActivity。需要在 AndroidManifest 登記 {@link HLogProvider}。
     */
    public static Intent shareIntent(Context context) throws Exception {
        Context c = context.getApplicationContext();
        File f = exportFile(c);
        Uri uri = HLogProvider.uriFor(c, f.getName());
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, f.getName())
                .putExtra(Intent.EXTRA_TITLE, f.getName())
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newRawUri(f.getName(), uri));
        Intent chooser = Intent.createChooser(send, "匯出 Log");
        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return chooser;
    }

    private static void deleteExports(Context c) {
        File[] old = new File(c.getCacheDir(), EXPORT_DIR).listFiles();
        if (old != null) for (File f : old) f.delete();
    }

    static final int LOGCAT_LINES = 600;

    private static String logcatTail() {
        java.lang.Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"logcat", "-d", "-v", "threadtime", "-t", String.valueOf(LOGCAT_LINES),
                    "--pid=" + Process.myPid()});
            String s = readAll(p.getInputStream());
            // 自己鏡像過去的 H/ 標籤已經在 APP Log 裡，不重複
            StringBuilder sb = new StringBuilder();
            for (String line : s.split("\n")) if (!line.contains(" H/")) sb.append(line).append('\n');
            return sb.length() == 0 ? "（沒有內容）" : sb.toString();
        } catch (Throwable t) {
            return "（無法讀取 logcat：" + t + "）";
        } finally {
            if (p != null) p.destroy();
        }
    }

    private static String header(Context c) {
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US);
        sb.append("===== ").append(appName).append(" Log 匯出 =====\n");
        sb.append("匯出時間：").append(f.format(new Date())).append("（").append(TimeZone.getDefault().getID()).append("）\n");
        sb.append("APP：").append(c.getPackageName()).append(" ").append(versionText(c)).append('\n');
        sb.append("裝置：").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append("（").append(Build.DEVICE).append("）\n");
        sb.append("Android：").append(Build.VERSION.RELEASE).append("（API ").append(Build.VERSION.SDK_INT).append("），ROM ").append(Build.DISPLAY).append('\n');
        sb.append("\n===== 背景限制與權限 =====\n");
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            sb.append("電池最佳化豁免：").append(yes(pm.isIgnoringBatteryOptimizations(c.getPackageName()))).append('\n');
            sb.append("省電模式：").append(yes(pm.isPowerSaveMode())).append('\n');
        } catch (Throwable t) { sb.append("電源狀態：讀取失敗 ").append(t).append('\n'); }
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            if (Build.VERSION.SDK_INT >= 28) sb.append("背景受限（使用者在設定裡限制）：").append(yes(am.isBackgroundRestricted())).append('\n');
        } catch (Throwable ignored) { }
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                UsageStatsManager us = (UsageStatsManager) c.getSystemService(Context.USAGE_STATS_SERVICE);
                sb.append("待機分組：").append(bucketText(us.getAppStandbyBucket())).append('\n');
            }
        } catch (Throwable ignored) { }
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                AlarmManager alarm = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
                sb.append("精準鬧鐘權限：").append(yes(alarm.canScheduleExactAlarms())).append('\n');
                AlarmManager.AlarmClockInfo next = alarm.getNextAlarmClock();
                sb.append("系統下一個鬧鐘（任何 APP）：").append(next == null ? "無"
                        : new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date(next.getTriggerTime()))).append('\n');
            }
        } catch (Throwable ignored) { }
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            sb.append("通知：").append(nm.areNotificationsEnabled() ? "允許" : "關閉").append('\n');
        } catch (Throwable ignored) { }
        if (Build.VERSION.SDK_INT >= 30) {
            sb.append("\n===== 最近的行程結束原因（新 → 舊） =====\n");
            try {
                ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
                List<ApplicationExitInfo> list = am.getHistoricalProcessExitReasons(c.getPackageName(), 0, 10);
                if (list.isEmpty()) sb.append("（沒有紀錄）\n");
                for (ApplicationExitInfo x : list) sb.append(exitText(x)).append('\n');
            } catch (Throwable t) { sb.append("讀取失敗：").append(t).append('\n'); }
        }
        return sb.toString();
    }

    private static String exitText(ApplicationExitInfo x) {
        if (Build.VERSION.SDK_INT < 30) return "";
        String when = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date(x.getTimestamp()));
        String d = x.getDescription();
        return when + " " + reasonText(x.getReason()) + "，重要度 " + x.getImportance()
                + (x.getProcessName() == null ? "" : "，" + x.getProcessName())
                + (d == null || d.isEmpty() ? "" : "：" + d);
    }

    private static String versionText(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return "v" + pi.versionName + "（" + code + "）";
        } catch (Throwable t) {
            return "版本不明";
        }
    }

    private static String processNameSuffix() {
        if (Build.VERSION.SDK_INT < 28) return "";
        try { return "（" + android.app.Application.getProcessName() + "）"; } catch (Throwable t) { return ""; }
    }

    private static String firstTime(File f) {
        if (f == null) return null;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line = r.readLine();
            return line != null && line.length() >= 16 && Character.isDigit(line.charAt(0)) ? line.substring(5, 16) : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String readAll(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        char[] buf = new char[8192];
        int n;
        while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
        return sb.toString();
    }

    private static String yes(boolean b) { return b ? "是" : "否"; }

    // ---------------- 純邏輯（有 JVM 測試） ----------------

    /** 2026-12-05 07:00:01.234 I [main] Alarm: 訊息 */
    public static String formatLine(long when, char level, String thread, String tag, String msg) {
        String m = msg == null ? "" : msg;
        if (m.length() > MAX_MESSAGE) m = m.substring(0, MAX_MESSAGE) + "…（截斷，原長 " + m.length() + " 字）";
        String time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new Date(when));
        return time + " " + level + " [" + thread + "] " + tag + ": " + mask(m);
    }

    /** app.log、app.1.log、app.2.log… */
    public static String fileName(int k) {
        return k == 0 ? "app.log" : "app." + k + ".log";
    }

    public static String exportName(String app, Date when) {
        return app + "-log-" + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(when) + ".txt";
    }

    /** 匯出檔名格式，HLogProvider 只開放符合的檔 */
    public static boolean isExportName(String name) {
        return name != null && name.matches("[A-Za-z0-9-]+-log-\\d{8}-\\d{4}\\.txt");
    }

    public static String sizeText(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return (bytes + 512) / 1024 + " KB";
        return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
    }

    private static final Pattern TW_ID = Pattern.compile("(?<![A-Za-z0-9])([A-Za-z])[1289A-Da-d]\\d{8}(?![A-Za-z0-9])");
    private static final Pattern MOBILE = Pattern.compile("(?<![0-9+])(?:\\+886[-\\s]?|0)9\\d{2}[-\\s]?\\d{3}[-\\s]?\\d{3}(?!\\d)");
    private static final Pattern TEL = Pattern.compile("(?<![0-9:.])\\(0\\d{1,2}\\)\\s?\\d{3,4}-?\\d{4}(?!\\d)|(?<![0-9:.\\-])0\\d{1,2}-\\d{3,4}-?\\d{4}(?![0-9])");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern BEARER = Pattern.compile("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]{8,}");
    private static final Pattern KEY_PREFIX = Pattern.compile("\\b(sk|gsk|pk|rk|xox[abp]|ghp|gho|AIza)[-_]?[A-Za-z0-9_-]{16,}");
    private static final Pattern KEY_PARAM = Pattern.compile("(?i)(\\b(?:api[_-]?key|access[_-]?token|token|key|secret|password|pwd)\\s*[=:]\\s*\"?)[^\\s\"&,;]{6,}");

    /**
     * 個資與金鑰遮罩：身分證／居留證、手機（含 +886）、市話、Email、Bearer token、常見 API key 前綴、key=…。
     * 寫檔前與匯出時都會跑；呼叫端仍不要把整段使用者內容（OCR 全文、對話全文）丟進 Log。
     */
    public static String mask(String s) {
        if (s == null || s.isEmpty()) return s;
        String out = s;
        out = BEARER.matcher(out).replaceAll("$1<已遮罩>");
        out = KEY_PARAM.matcher(out).replaceAll("$1<已遮罩>");
        out = KEY_PREFIX.matcher(out).replaceAll("<金鑰已遮罩>");
        out = EMAIL.matcher(out).replaceAll("<email>");
        Matcher m = TW_ID.matcher(out);
        StringBuffer sb = new StringBuffer();
        while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement(m.group(1).toUpperCase(Locale.US) + "*********"));
        m.appendTail(sb);
        out = sb.toString();
        out = MOBILE.matcher(out).replaceAll("09**-***-***");
        out = TEL.matcher(out).replaceAll("(0*)****-****");
        return out;
    }

    public static String reasonText(int r) {
        switch (r) {
            case 1: return "自己結束（EXIT_SELF）";
            case 2: return "訊號結束（SIGNALED）";
            case 3: return "低記憶體被殺（LOW_MEMORY）";
            case 4: return "當掉（CRASH）";
            case 5: return "原生程式當掉（CRASH_NATIVE）";
            case 6: return "沒有回應（ANR）";
            case 7: return "初始化失敗（INITIALIZATION_FAILURE）";
            case 8: return "權限變更（PERMISSION_CHANGE）";
            case 9: return "資源用量過高（EXCESSIVE_RESOURCE_USAGE）";
            case 10: return "使用者要求（USER_REQUESTED：強制停止、更新、清除資料）";
            case 11: return "使用者停用 APP（USER_STOPPED）";
            case 12: return "依賴的套件被移除（DEPENDENCY_DIED）";
            case 13: return "其他（OTHER，常見是系統或省電管理殺掉）";
            case 14: return "被凍結（FREEZER）";
            case 15: return "套件狀態改變（PACKAGE_STATE_CHANGE）";
            case 16: return "套件更新（PACKAGE_UPDATED）";
            default: return "不明（" + r + "）";
        }
    }

    public static String bucketText(int b) {
        switch (b) {
            case 5: return "豁免（EXEMPTED）";
            case 10: return "使用中（ACTIVE）";
            case 20: return "常用（WORKING_SET）";
            case 30: return "偶爾（FREQUENT）";
            case 40: return "很少（RARE：背景工作與鬧鐘可能被延後）";
            case 45: return "受限（RESTRICTED：背景工作一天只跑一次）";
            case 50: return "從不（NEVER）";
            default: return "不明（" + b + "）";
        }
    }

    static String stackText(Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        String s = sw.toString();
        // 太長的堆疊只留前 60 行（Caused by 通常在前面已出現）
        String[] lines = s.split("\n");
        if (lines.length <= 60) return s.trim();
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < 60; k++) sb.append(lines[k]).append('\n');
        return sb.append("…（共 ").append(lines.length).append(" 行）").toString();
    }
}
