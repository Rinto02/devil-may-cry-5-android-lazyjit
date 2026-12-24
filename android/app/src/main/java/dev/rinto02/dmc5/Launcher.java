package dev.rinto02.dmc5;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.view.Gravity;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Clean DMC5 launcher: import, play, driver selection, log export. */
public class Launcher extends Activity {
    private static final int PICK_FOLDER = 1, PICK_PACK = 2, PICK_DRIVER = 3, EXPORT_LOG = 4, EXPORT_SAVE = 5, IMPORT_SAVE = 6;
    static final String PREFS = "dmc5re2jit";

    private TextView status;
    private ProgressBar bar;
    private Button play, importBtn, packBtn, cancelBtn;
    private Button drvBtn, gfxBtn, resBtn, fpsBtn, scaleBtn, importDrvBtn, removeDrvBtn, exportLogBtn;
    private LinearLayout removeDrvRow;
    private android.os.ParcelFileDescriptor packFd;
    private GameImporter importer;
    private final Handler ui = new Handler(Looper.getMainLooper());
    static native int nativeGpuPercent();
    private static boolean nativeLoaded = false;
    static synchronized boolean loadNativeForStats() {
        if (nativeLoaded) return true;
        try { System.loadLibrary("SDL3"); System.loadLibrary("main"); nativeLoaded = true; }
        catch (Throwable e) { nativeLoaded = false; }
        return nativeLoaded;
    }

    /** All mounted app-specific game directories (internal + removable SD cards). */
    static List<File> allImportDirs(Activity a) {
        List<File> out = new ArrayList<>();
        File[] ext = a.getExternalFilesDirs(null);
        if (ext != null) {
            for (File f : ext) {
                if (f != null && Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(f))) {
                    out.add(new File(f, "game"));
                }
            }
        }
        if (out.isEmpty()) {
            File def = a.getExternalFilesDir(null);
            if (def != null) out.add(new File(def, "game"));
        }
        return out;
    }

    /** All mounted OBB directories (internal + removable SD cards). */
    static List<File> allObbDirs(Activity a) {
        List<File> out = new ArrayList<>();
        File[] obbs = a.getObbDirs();
        if (obbs != null) {
            for (File f : obbs) {
                if (f != null && Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(f))) {
                    out.add(f);
                }
            }
        }
        return out;
    }

    /** Preferred import destination: mounted volume with the most free space (prefers SD card for 23.5 GB PAK). */
    static File bestImportDir(Activity a) {
        List<File> dirs = allImportDirs(a);
        File best = dirs.get(0);
        long bestFree = GameImporter.freeBytes(best);
        for (int i = 1; i < dirs.size(); i++) {
            File cand = dirs.get(i);
            long free = GameImporter.freeBytes(cand);
            if (free > bestFree) { best = cand; bestFree = free; }
        }
        return best;
    }

    static boolean isSdCard(Activity a, File dir) {
        File[] ext = a.getExternalFilesDirs(null);
        if (ext != null && ext.length > 1) {
            String p = dir.getAbsolutePath();
            for (int i = 1; i < ext.length; i++) {
                if (ext[i] != null && p.startsWith(ext[i].getAbsolutePath())) return true;
            }
        }
        return false;
    }

    /** Locates installed game data across internal storage, removable SD card, and OBB dirs. */
    static File gameDir(Activity a) {
        for (File d : allImportDirs(a)) {
            if (GameImporter.installed(d)) return d;
        }
        for (File o : allObbDirs(a)) {
            if (GameImporter.installed(o)) return o;
        }
        return bestImportDir(a);
    }

    /** Accessible save directory in Android/media/<pkg>/saves with .nomedia (falls back to userDir/steam_saves). */
    @SuppressWarnings("deprecation")
    static File saveDir(Activity a) {
        File[] media = a.getExternalMediaDirs();
        if (media != null && media.length > 0 && media[0] != null
                && Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(media[0]))) {
            File s = new File(media[0], "saves");
            s.mkdirs();
            try { new File(media[0], ".nomedia").createNewFile(); } catch (Exception ignored) { }
            return s;
        }
        File fallback = new File(userDir(a), "steam_saves");
        fallback.mkdirs();
        return fallback;
    }

    static File userDir(Activity a) { return new File(a.getExternalFilesDir(null), "user"); }
    static File jitCacheDir(Activity a) { return new File(userDir(a), "jit_cache"); }

    private int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    private String driverLabel(SharedPreferences p) {
        String mode = p.getString(VulkanDriverManager.PREF_DRIVER_MODE, "auto");
        if ("turnip".equals(mode)) return getString(R.string.drv_turnip);
        if ("system".equals(mode)) return getString(R.string.drv_system);
        VulkanDriverManager.CustomDriver cd = VulkanDriverManager.findSelected(this, p);
        if (cd != null) return getString(R.string.drv_custom, cd.name);
        return getString(R.string.drv_auto);
    }

    private void updateSettingButtons() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        VulkanDriverManager.CustomDriver cd0 = VulkanDriverManager.findSelected(this, p);
        String drvName = cd0 != null ? cd0.name.replaceFirst("^Mesa\\s+", "").replaceFirst("-(20\\d\\d).*$", "") : driverLabel(p);
        drvBtn.setText("< " + drvName + " >");
        drvBtn.setSingleLine(true);
        drvBtn.setEllipsize(null);
        drvBtn.setPadding(dp(6), 0, dp(6), 0);
        VulkanDriverManager.CustomDriver selCustom = VulkanDriverManager.findSelected(this, p);
        if (removeDrvRow != null) removeDrvRow.setVisibility(selCustom != null ? View.VISIBLE : View.GONE);
        if (gfxBtn != null) {
            String g = p.getString("gfx_preset", "low");
            gfxBtn.setText("< " + g.substring(0, 1).toUpperCase() + g.substring(1) + " >");
        }
        if (resBtn != null) {
            String r = p.getString("res_mode", "720");
            String lbl = "540".equals(r) ? "960x540" : "900".equals(r) ? "1600x900"
                    : "1080".equals(r) ? "1920x1080" : "1280x720";
            resBtn.setText("< " + lbl + " >");
        }
        if (scaleBtn != null) {
            String s = p.getString("render_scale", "85");
            scaleBtn.setText("< " + s + "% >");
        }
        if (fpsBtn != null) {
            String f = p.getString("fps_cap", "60");
            fpsBtn.setText("< " + ("0".equals(f) ? "Unlimited" : f + " FPS") + " >");
        }
    }

    private void cyclePref(String key, String[] vals) {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        String cur = p.getString(key, "fps_cap".equals(key) ? "60" : "render_scale".equals(key) ? "85" : vals[0].equals("low") ? "low" : "720");
        int idx = java.util.Arrays.asList(vals).indexOf(cur);
        p.edit().putString(key, vals[(idx + 1) % vals.length]).apply();
        updateSettingButtons();
    }

    private void cycleDriver() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        List<String> modes = new ArrayList<>();
        modes.add("auto");
        modes.add("turnip");
        modes.add("system");
        for (VulkanDriverManager.CustomDriver d : VulkanDriverManager.list(this)) {
            modes.add("custom:" + d.id);
        }
        String cur = p.getString(VulkanDriverManager.PREF_DRIVER_MODE, "auto");
        int idx = modes.indexOf(cur);
        String next = modes.get((idx + 1) % modes.size());
        p.edit().putString(VulkanDriverManager.PREF_DRIVER_MODE, next).apply();
        updateSettingButtons();
    }

    private String readSmallFile(File f) {
        if (!f.isFile()) return "";
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), 4096)];
            int n = fis.read(b);
            return n > 0 ? new String(b, 0, n, StandardCharsets.UTF_8).trim() : "";
        } catch (Exception e) {
            return "";
        }
    }

    private void appendDiagnosticHeader(StringBuilder sb) {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        sb.append("=== Devil May Cry 5 Android Diagnostic Header ===\n[dmc5-jit-v2] profile exe=DevilMayCry5.exe size=136837096 entry_rva=0x4492134 dx11=forced cap=").append(p.getString("fps_cap", "60")).append("\n");
        boolean hasAot = Dmc5Activity.hasBundledAot(this);
        sb.append("App: v").append(BuildConfig.VERSION_NAME)
          .append(" (code ").append(BuildConfig.VERSION_CODE)
          .append(hasAot ? ", ARM64 AOT + Lazy JIT dmc5jit" : (BuildConfig.LAZY_JIT ? ", Lazy JIT dmc5jit" : ", AOT")).append(")\n");
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
          .append(" (Android ").append(Build.VERSION.RELEASE).append(" / API ").append(Build.VERSION.SDK_INT);
        if (Build.VERSION.SDK_INT >= 31 && Build.SOC_MODEL != null && !Build.SOC_MODEL.isEmpty()) {
            sb.append(" / SoC ").append(Build.SOC_MODEL);
        }
        sb.append(")\n");
        sb.append("Settings: fps=").append(p.getString("fps_cap", "60")).append(" scale=").append(p.getString("render_scale", "85")).append(" driver=")
          .append(p.getString(VulkanDriverManager.PREF_DRIVER_MODE, "auto")).append('\n');
        VulkanDriverManager.CustomDriver cd = VulkanDriverManager.findSelected(this, p);
        if (cd != null) {
            sb.append("Custom Vulkan Driver: ").append(cd.name).append(" (").append(cd.dirPath).append('/').append(cd.libName).append(")\n");
        }
        String lastDiag = readSmallFile(new File(userDir(this), "last_diag.txt"));
        if (!lastDiag.isEmpty()) {
            sb.append(lastDiag).append('\n');
        } else {
            String gpuModel = readSmallFile(new File("/sys/class/kgsl/kgsl-3d0/gpu_model"));
            if (!gpuModel.isEmpty()) sb.append("GPU: ").append(gpuModel).append('\n');
        }
        sb.append("GameDir: ").append(gameDir(this).getAbsolutePath()).append('\n');
        sb.append("=================================================\n");
    }

    private void appendTailFiltered(StringBuilder sb, File f, long maxBytes, String tag) {
        if (!f.isFile()) { sb.append("(not present)\n"); return; }
        long len = f.length();
        if (len <= 0L) { sb.append("(empty)\n"); return; }
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            int cap = (int) Math.min(len, maxBytes);
            if (len > cap) {
                raf.seek(len - cap);
                sb.append("[").append(tag).append("] truncated first ").append((len - cap) / 1024L).append(" KB of ").append(f.getName()).append('\n');
            }
            byte[] buf = new byte[cap];
            raf.readFully(buf);
            String text = new String(buf, StandardCharsets.UTF_8);
            String[] lines = text.split("\n");
            int start = len > cap && lines.length > 1 ? 1 : 0;
            int suppressed = 0;
            for (int i = start; i < lines.length; i++) {
                String line = lines[i];
                /* Collapse repetitive teardown/DXGI query spam so real errors stay visible */
                if (line.contains("Unknown interface query") || line.contains("DeleteCriticalSection")
                        || line.contains("VirtualFree") || line.startsWith("warn:  hp: fence sync")) {
                    suppressed++;
                    continue;
                }
                sb.append(line).append('\n');
            }
            if (suppressed > 0) sb.append("[").append(tag).append("] filtered ").append(suppressed).append(" noisy lines\n");
        } catch (Exception e) {
            sb.append("[").append(tag).append("] read error (").append(f.getName()).append("): ").append(e.getMessage()).append('\n');
        }
    }

    private String buildExportLog() {
        StringBuilder sb = new StringBuilder(65536);
        appendDiagnosticHeader(sb);
        File u = userDir(this);
        sb.append("\n=== runtime.log ===\n");
        appendTailFiltered(sb, new File(u, "runtime.log"), 2L * 1024L * 1024L, "export-log");

        File errFile = new File(u, "stderr.log");
        if (errFile.isFile() && errFile.length() > 0L) {
            sb.append("\n=== stderr.log ===\n");
            appendTailFiltered(sb, errFile, 512L * 1024L, "export-log");
        }

        File[] extras = u.listFiles((dir, name) -> {
            String lo = name.toLowerCase(Locale.US);
            return lo.startsWith("crash") || lo.startsWith("stopdump") || lo.startsWith("port-last-trap")
                    || lo.endsWith("_d3d11.log") || lo.endsWith(".dmp.txt");
        });
        if (extras != null && extras.length > 0) {
            java.util.Arrays.sort(extras, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            int count = Math.min(extras.length, 4);
            for (int i = 0; i < count; i++) {
                if (!extras[i].isFile() || extras[i].length() <= 0L) continue;
                sb.append("\n=== ").append(extras[i].getName()).append(" ===\n");
                appendTailFiltered(sb, extras[i], 256L * 1024L, "export-log");
            }
        }

        sb.append("\n=== logcat (recent process lines) ===\n");
        try {
            Process proc = new ProcessBuilder("logcat", "-d", "-t", "200", "--pid=" + android.os.Process.myPid())
                    .redirectErrorStream(true).start();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                int totalChars = 0;
                while ((line = br.readLine()) != null && totalChars < 65536) {
                    sb.append(line).append('\n');
                    totalChars += line.length() + 1;
                }
            }
            proc.destroy();
        } catch (Exception e) {
            sb.append("(logcat unavailable: ").append(e.getMessage()).append(")\n");
        }
        return sb.toString();
    }

    private void exportRuntimeLog() {
        String ts = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new java.util.Date());
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TITLE, "dmc5-log-" + ts + ".txt");
        try {
            startActivityForResult(i, EXPORT_LOG);
        } catch (Exception e) {
            status.setText(getString(R.string.status_log_export_failed, String.valueOf(e.getMessage())));
        }
    }

    /* Angled hexagonal plate exactly like the design: red glow START, blue others. */
    private BitmapDrawable plate(boolean red) {
        int w = 720, h = 110, cut = 42;
        Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bm);
        Path path = new Path();
        path.moveTo(cut, 4); path.lineTo(w - cut, 4); path.lineTo(w - 4, h / 2f);
        path.lineTo(w - cut, h - 4); path.lineTo(cut, h - 4); path.lineTo(4, h / 2f); path.close();
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setShader(new LinearGradient(0, 0, w, 0,
            red ? new int[]{Color.argb(235,90,18,22), Color.argb(235,190,45,45), Color.argb(235,40,20,28)}
                : new int[]{Color.argb(235,16,34,48), Color.argb(235,38,80,105), Color.argb(235,12,22,34)},
            null, Shader.TileMode.CLAMP));
        cv.drawPath(path, fill);
        Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        edge.setStyle(Paint.Style.STROKE); edge.setStrokeWidth(4f);
        edge.setColor(red ? Color.rgb(255,120,110) : Color.rgb(140,225,245));
        edge.setShadowLayer(16f, 0, 0, red ? Color.RED : Color.rgb(60,180,220));
        cv.drawPath(path, edge);
        return new BitmapDrawable(getResources(), bm);
    }

    private Button menuButton(String icon, String desc, boolean red, Runnable action) {
        Button btn = new Button(this);
        btn.setText(icon + "   " + desc);
        btn.setContentDescription(desc);
        btn.setTextColor(Color.WHITE);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        btn.setLetterSpacing(0.08f);
        btn.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        btn.setPadding(dp(34), 0, dp(12), 0);
        btn.setAllCaps(true);
        btn.setBackground(plate(red));
        btn.setOnClickListener(v -> action.run());
        return btn;
    }

    private Button panelButton(String text, Runnable action) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setTextColor(Color.WHITE);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        btn.setLetterSpacing(0.06f);
        btn.setGravity(Gravity.CENTER);
        btn.setAllCaps(true);
        btn.setBackground(plate(true));
        btn.setOnClickListener(v -> action.run());
        return btn;
    }

    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }
    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) immersive();
    }

    private LinearLayout panel(String titleText) {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(14), dp(8), dp(14), dp(10));
        TextView t = new TextView(this);
        t.setText("\u2766  " + titleText.toUpperCase(Locale.US));
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLetterSpacing(0.18f);
        panel.addView(t);
        View divider = new View(this);
        divider.setBackgroundColor(Color.argb(200, 220, 45, 70));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        dlp.topMargin = dp(5); dlp.bottomMargin = dp(3);
        panel.addView(divider, dlp);
        return panel;
    }

    /* Shadow-style row: label left, value/action chip right. */
    private LinearLayout row(String label, Button chip) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(12), dp(1), dp(6), dp(1));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(170, 6, 8, 14));
        bg.setCornerRadius(dp(3));
        bg.setStroke(dp(1), Color.argb(160, 220, 45, 70));
        r.setBackground(bg);
        TextView t = new TextView(this);
        t.setText(label.toUpperCase(Locale.US));
        t.setTextColor(Color.rgb(250, 230, 230));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        t.setLetterSpacing(0.04f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setSingleLine(true);
        t.setIncludeFontPadding(true);
        t.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(t, new LinearLayout.LayoutParams(dp(136), ViewGroup.LayoutParams.MATCH_PARENT));
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        chip.setSingleLine(true);
        chip.setEllipsize(null);
        chip.setGravity(Gravity.CENTER);
        chip.setIncludeFontPadding(true);
        chip.setMinHeight(0);
        chip.setMinimumHeight(0);
        chip.setPadding(dp(8), 0, dp(8), 0);
        chip.setBackground(plate(true));
        chip.setLayoutParams(new LinearLayout.LayoutParams(0, dp(36), 1f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        lp.topMargin = dp(4);
        r.setLayoutParams(lp);
        r.addView(chip);
        return r;
    }

    private LinearLayout footer(Runnable back) {
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.HORIZONTAL);
        f.setGravity(Gravity.CENTER_VERTICAL);
        f.setPadding(dp(4), dp(5), dp(4), 0);
        if (back != null) {
            Button b = panelButton("\u2190 BACK", back);
            b.setBackground(plate(true));
            b.setMinHeight(0); b.setMinimumHeight(0); b.setPadding(0,0,0,0); b.setIncludeFontPadding(true);
            b.setLayoutParams(new LinearLayout.LayoutParams(dp(112), dp(40)));
            f.addView(b);
        }
        TextView t = new TextView(this);
        t.setText("   A  Confirm      B  Back");
        t.setTextColor(Color.rgb(238, 205, 205));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        f.addView(t);
        return f;
    }

    private void showPanel(LinearLayout target, LinearLayout... all) {
        for (LinearLayout p : all) p.setVisibility(p == target ? View.VISIBLE : View.GONE);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        immersive();
        if (!isTaskRoot() && Intent.ACTION_MAIN.equals(getIntent().getAction())
                && getIntent().hasCategory(Intent.CATEGORY_LAUNCHER)) {
            finish();
            return;
        }
        for (File d : allImportDirs(this)) d.mkdirs();
        userDir(this).mkdirs();
        saveDir(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        ImageView bgImg = new ImageView(this);
        bgImg.setImageResource(R.drawable.launcher_bg);
        bgImg.setScaleType(ImageView.ScaleType.FIT_XY);
        root.addView(bgImg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        /* Shadow-style left framed panel; DMC5 artwork/character stays visible right. */
        FrameLayout leftFrame = new FrameLayout(this);
        /* Approved 16:9 menu image is the launcher: logo/panel/buttons are in
           the artwork, real clickable zones sit exactly over them. */
        leftFrame.setBackgroundColor(Color.TRANSPARENT);
        root.addView(leftFrame);

        LinearLayout mainPanel = panel("Devil May Cry 5");
        LinearLayout optionsPanel = panel(getString(R.string.menu_options));
        LinearLayout logsPanel = panel(getString(R.string.menu_logs));
        LinearLayout aboutPanel = panel(getString(R.string.menu_about));
        LinearLayout[] allPanels = { mainPanel, optionsPanel, logsPanel, aboutPanel };
        for (LinearLayout pn : allPanels) {
            pn.setVisibility(pn == mainPanel ? View.VISIBLE : View.GONE);
            leftFrame.addView(pn, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        mainPanel.removeAllViews();
        mainPanel.setPadding(0, 0, 0, 0);
        for (LinearLayout pn : new LinearLayout[] { optionsPanel, logsPanel, aboutPanel }) {
            GradientDrawable pbg = new GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    new int[]{Color.argb(242,4,5,10), Color.argb(242,18,6,12), Color.argb(242,4,8,14)});
            pbg.setCornerRadius(dp(4));
            pbg.setStroke(dp(1), Color.rgb(220, 45, 70));
            pn.setBackground(pbg);
        }
        Runnable toMain = () -> showPanel(mainPanel, allPanels);

        /* OPTIONS rows inside the left panel: driver/folder/save with value chips. */
        LinearLayout optRows = new LinearLayout(this);
        optRows.setOrientation(LinearLayout.VERTICAL);
        drvBtn = panelButton("", () -> cycleDriver());
        optRows.addView(row("Driver", drvBtn));
        gfxBtn = panelButton("", () -> cyclePref("gfx_preset",
                new String[]{"low", "medium", "high"}));
        optRows.addView(row("Graphics", gfxBtn));
        resBtn = panelButton("", () -> cyclePref("res_mode",
                new String[]{"540", "720", "900", "1080"}));
        optRows.addView(row("Resolution", resBtn));
        scaleBtn = panelButton("", () -> cyclePref("render_scale",
                new String[]{"100", "85", "70"}));
        optRows.addView(row("Render Scale", scaleBtn));
        fpsBtn = panelButton("", () -> cyclePref("fps_cap",
                new String[]{"30", "60", "90", "120", "0"}));
        optRows.addView(row("FPS Cap", fpsBtn));
        importBtn = panelButton("Choose", () -> pickFolder());
        optRows.addView(row(getString(R.string.btn_import_folder), importBtn));
        packBtn = panelButton("Choose", () -> pickPack());
        optRows.addView(row(getString(R.string.btn_import_pack), packBtn));
        cancelBtn = panelButton(getString(R.string.btn_cancel), () -> { if (importer != null) importer.cancel(); });
        cancelBtn.setVisibility(View.GONE);
        optRows.addView(row("Import", cancelBtn));
        Button exportSaveBtn = panelButton("Export", () -> exportSave());
        optRows.addView(row("Export Save", exportSaveBtn));
        Button importSaveBtn = panelButton("Import", () -> pickSaveImport());
        optRows.addView(row("Import Save", importSaveBtn));
        Button deleteSaveBtn = panelButton("Delete", () -> {});
        deleteSaveBtn.setOnClickListener(v -> {
            if ("Delete".equals(deleteSaveBtn.getText().toString())) {
                deleteSaveBtn.setText("Tap again!");
            } else {
                deleteRecursive(saveDir(this));
                saveDir(this).mkdirs();
                deleteSaveBtn.setText("Delete");
                status.setVisibility(View.VISIBLE);
                status.setText("Save deleted");
            }
        });
        optRows.addView(row("Delete Save", deleteSaveBtn));
        Button layoutBtn = panelButton("Edit", () -> {
            FrameLayout overlay = new FrameLayout(this);
            overlay.setBackgroundColor(Color.argb(235, 4, 6, 12));
            PadView pad = new PadView(this);
            pad.setEditMode(true);
            overlay.addView(pad, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout bar2 = new LinearLayout(this);
            bar2.setOrientation(LinearLayout.HORIZONTAL);
            bar2.setGravity(Gravity.CENTER);
            String[] labels = { "Done", "Reset", "Size -", "Size +", "Opacity -", "Opacity +" };
            for (String lb : labels) {
                Button cb = panelButton(lb, () -> {});
                cb.setLayoutParams(new LinearLayout.LayoutParams(dp(118), dp(42)));
                cb.setOnClickListener(v -> {
                    if (lb.equals("Done")) root.removeView(overlay);
                    else if (lb.equals("Reset")) pad.resetLayout();
                    else if (lb.equals("Size -")) pad.resizeSelected(0.9f);
                    else if (lb.equals("Size +")) pad.resizeSelected(1.1f);
                    else if (lb.equals("Opacity -")) pad.adjustOpacity(-0.1f);
                    else pad.adjustOpacity(0.1f);
                });
                bar2.addView(cb);
            }
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            blp.bottomMargin = dp(10);
            overlay.addView(bar2, blp);
            root.addView(overlay, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        });
        optRows.addView(row("Layout Editor", layoutBtn));
        importDrvBtn = panelButton("Import", () -> pickDriver());
        optRows.addView(row(getString(R.string.btn_import_driver), importDrvBtn));
        removeDrvBtn = panelButton("Remove", () -> {
            SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
            VulkanDriverManager.CustomDriver cd = VulkanDriverManager.findSelected(this, p);
            if (cd != null) {
                VulkanDriverManager.remove(this, cd.id);
                p.edit().putString(VulkanDriverManager.PREF_DRIVER_MODE, "auto").apply();
                updateSettingButtons();
                status.setText(R.string.drv_removed);
            }
        });
        removeDrvRow = row(getString(R.string.btn_remove_driver), removeDrvBtn);
        optRows.addView(removeDrvRow);
        ScrollView optScroll = new ScrollView(this);
        optScroll.setVerticalScrollBarEnabled(true);
        optScroll.setScrollbarFadingEnabled(false);
        optScroll.setFillViewport(true);
        optScroll.addView(optRows);
        optionsPanel.addView(optScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        optionsPanel.addView(footer(toMain));

        /* LOGS inside left panel. */
        TextView logView = new TextView(this);
        logView.setTextColor(Color.rgb(245, 205, 205));
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        logView.setTypeface(Typeface.MONOSPACE);
        ScrollView logScroll = new ScrollView(this);
        logScroll.addView(logView);
        logsPanel.addView(logScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        exportLogBtn = panelButton("Export Logs", () -> exportRuntimeLog());
        logsPanel.addView(row(getString(R.string.btn_export_log), exportLogBtn));
        logsPanel.addView(footer(toMain));

        /* ABOUT inside left panel. */
        TextView about = new TextView(this);
        about.setText(getString(R.string.about_text, BuildConfig.VERSION_NAME));
        about.setTextColor(Color.rgb(236, 232, 228));
        about.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        about.setPadding(0, dp(14), 0, 0);
        about.setGravity(Gravity.CENTER_HORIZONTAL);
        about.setLineSpacing(dp(6), 1f);
        aboutPanel.addView(about, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        aboutPanel.addView(footer(toMain));

        /* Main menu rows. */
        play = menuButton("\u25B6", getString(R.string.menu_start), true, () -> {
            if (GameImporter.installed(gameDir(this))) startGame();
            else showPanel(optionsPanel, allPanels);
        });
        Button optionsBtn = menuButton("\u2699", getString(R.string.menu_options), false,
                () -> showPanel(optionsPanel, allPanels));
        Button logsBtn = menuButton("\u2630", getString(R.string.menu_logs), false, () -> {
            StringBuilder sb = new StringBuilder();
            appendTailFiltered(sb, new File(userDir(this), "runtime.log"), 64L * 1024L, "log");
            logView.setText(sb.toString());
            showPanel(logsPanel, allPanels);
        });
        Button aboutBtn = menuButton("\u24D8", getString(R.string.menu_about), false,
                () -> showPanel(aboutPanel, allPanels));
        float[] weights = { 39f, 11f, 1.5f, 10f, 1.5f, 9.5f, 2f, 10f, 15.5f };
        Button[] zones = { play, optionsBtn, logsBtn, aboutBtn };
        int zi = 0;
        for (int i = 0; i < weights.length; i++) {
            if (i % 2 == 1) {
                Button mb = zones[zi++];
                mb.setText("");
                mb.setBackgroundColor(Color.TRANSPARENT);
                mainPanel.addView(mb, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, weights[i]));
            } else {
                View sp = new View(this);
                mainPanel.addView(sp, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, weights[i]));
            }
        }

        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        status.setShadowLayer(4f, 0f, 1f, Color.BLACK);
        FrameLayout.LayoutParams statusLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        statusLp.bottomMargin = dp(6);
        status.setVisibility(View.GONE);
        root.addView(status, statusLp);

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setVisibility(View.GONE);
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(8), Gravity.BOTTOM);
        root.addView(bar, barLp);

        root.addOnLayoutChangeListener((v, l, t, r, bot, ol, ot, orr, obot) -> {
            int w = r - l, h = bot - t;
            if (w <= 0 || h <= 0) return;
            int wantW = (int) (w * 0.41f);
            /* Guard: setLayoutParams on every layout change re-requested
               layout inside the layout pass (184 requestLayout warnings,
               CPU heat in launcher). Only apply on real size change. */
            if (leftFrame.getWidth() == wantW && leftFrame.getHeight() == h) return;
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    wantW, h, Gravity.LEFT);
            leftFrame.setLayoutParams(lp);
        });

        /* Top-right stats panels like user design: angled red/black FPS graph,
           CPU/GPU, ping, RAM, battery, time. Real values or --, never faked. */
        StatsPanelView stats = new StatsPanelView(this);
        FrameLayout.LayoutParams statsLp = new FrameLayout.LayoutParams(dp(348), dp(122),
                Gravity.TOP | Gravity.RIGHT);
        statsLp.setMargins(0, dp(10), dp(10), 0);
        root.addView(stats, statsLp);
        stats.start();

        { SharedPreferences pp = getSharedPreferences(PREFS, MODE_PRIVATE);
          if (!pp.getBoolean("cap60_v046", false))
              pp.edit().putString("fps_cap", "60").putBoolean("cap60_v046", true).apply(); }
        setContentView(root);
        updateSettingButtons();
        refresh();
        if (!GameImporter.installed(gameDir(this))) {
            showPanel(optionsPanel, mainPanel, optionsPanel, logsPanel, aboutPanel);
        }
        if (getIntent().getBooleanExtra("autostart", false) && GameImporter.installed(gameDir(this))) {
            startGame();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        updateSettingButtons();
        if (play != null && importer == null) refresh();
    }

    private void refresh() {
        File found = gameDir(this);
        boolean ok = GameImporter.installed(found);
        List<File> packSearch = new ArrayList<>(allObbDirs(this));
        packSearch.add(GameImporter.HUB_FALLBACK);
        File pack = ok ? null : GameImporter.findPack(packSearch);
        if (pack != null && importer == null) { unpack(pack, pack::delete); return; }
        play.setEnabled(true);
        status.setVisibility(View.GONE); /* no Ready/clutter text on launcher */
    }

    private void setBusy(boolean busy) {
        play.setEnabled(!busy);
        importBtn.setEnabled(!busy);
        packBtn.setEnabled(!busy);
        cancelBtn.setVisibility(busy ? View.VISIBLE : View.GONE);
        bar.setVisibility(busy ? View.VISIBLE : View.GONE);
        if (status != null) status.setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    private void unpack(File pack, Runnable afterwards) {
        setBusy(true);
        File dest = bestImportDir(this);
        importer = new GameImporter(this, dest, (file, done, total, bps) -> ui.post(() -> {
            bar.setProgress(total > 0 ? (int) (done * 1000 / total) : 0);
            String rate = bps > 0 ? String.format(Locale.ROOT, " (%.0f MB/s)", bps / 1e6) : "";
            status.setText(getString(R.string.progress_extracting, file, done / 1e9, total / 1e9, rate));
        }));
        final GameImporter imp = importer;
        final android.os.ParcelFileDescriptor pfd = packFd;
        new Thread(() -> {
            GameImporter.Result r;
            if (pfd != null) {
                try (java.io.FileInputStream fis = new java.io.FileInputStream(pfd.getFileDescriptor())) {
                    r = imp.extractPack(fis.getChannel(), afterwards);
                } catch (Exception e) {
                    r = new GameImporter.Result(false, getString(R.string.imp_extract_failed, String.valueOf(e.getMessage())));
                }
            } else {
                r = imp.extractPack(pack, afterwards);
            }
            final GameImporter.Result res = r;
            ui.post(() -> {
                importer = null;
                if (packFd != null) { try { packFd.close(); } catch (Exception ignored) { } packFd = null; }
                setBusy(false);
                refresh();
                boolean ok = GameImporter.installed(gameDir(this));
                play.setEnabled(true);
                status.setText(ok ? getString(R.string.status_ready_to_play, res.message) : res.message);
            });
        }, "unpack").start();
    }

    private void exportSave() {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/zip");
        i.putExtra(Intent.EXTRA_TITLE, "dmc5-save.zip");
        startActivityForResult(i, EXPORT_SAVE);
    }
    private void pickSaveImport() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[] { "application/zip", "application/x-zip-compressed" });
        startActivityForResult(i, IMPORT_SAVE);
    }
    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        f.delete();
    }
    private static void zipDir(File root, File dir, java.util.zip.ZipOutputStream zos) throws Exception {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (k.isDirectory()) zipDir(root, k, zos);
            else {
                String name = root.toURI().relativize(k.toURI()).getPath();
                zos.putNextEntry(new java.util.zip.ZipEntry(name));
                try (java.io.FileInputStream in = new java.io.FileInputStream(k)) {
                    byte[] buf = new byte[65536]; int n;
                    while ((n = in.read(buf)) > 0) zos.write(buf, 0, n);
                }
                zos.closeEntry();
            }
        }
    }
    private void startGame() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        Intent i = new Intent(this, Dmc5Activity.class);
        i.putExtra("game_dir", gameDir(this).getAbsolutePath());
        i.putExtra("user_dir", userDir(this).getAbsolutePath());
        i.putExtra("save_dir", saveDir(this).getAbsolutePath());
        i.putExtra("res_mode", p.getString("res_mode", "720"));
        i.putExtra("gfx_preset", p.getString("gfx_preset", "low"));
        try { i.putExtra("fps_cap", Integer.parseInt(p.getString("fps_cap", "60"))); } catch (Exception e) { i.putExtra("fps_cap", 60); }
        try { i.putExtra("render_scale", Integer.parseInt(p.getString("render_scale", "85"))); } catch (Exception e) { i.putExtra("render_scale", 85); }
        VulkanDriverManager.CustomDriver cd = VulkanDriverManager.findSelected(this, p);
        if (cd != null) {
            i.putExtra("vk_driver", "custom");
            i.putExtra("vk_dir", cd.dirPath);
            i.putExtra("vk_lib", cd.libName);
            i.putExtra("vk_name", cd.name);
        } else {
            i.putExtra("vk_driver", p.getString(VulkanDriverManager.PREF_DRIVER_MODE, "auto"));
        }
        startActivity(i);
    }

    private void pickPack() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[] { "application/zip", "application/x-zip-compressed", "application/octet-stream" });
        startActivityForResult(i, PICK_PACK);
    }

    private void pickDriver() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, PICK_DRIVER);
    }

    private void pickFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        startActivityForResult(i, PICK_FOLDER);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == EXPORT_SAVE && res == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            new Thread(() -> {
                try (java.io.OutputStream os = getContentResolver().openOutputStream(uri, "wt");
                     java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(os)) {
                    zipDir(saveDir(this), saveDir(this), zos);
                    ui.post(() -> { status.setVisibility(View.VISIBLE); status.setText("Save exported"); });
                } catch (Exception e) {
                    ui.post(() -> { status.setVisibility(View.VISIBLE); status.setText("Save export failed: " + e.getMessage()); });
                }
            }, "save-export").start();
            return;
        }
        if (req == IMPORT_SAVE && res == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            new Thread(() -> {
                try {
                    // validate first
                    boolean hasSave = false;
                    try (java.io.InputStream in = getContentResolver().openInputStream(uri);
                         java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(in)) {
                        java.util.zip.ZipEntry e;
                        while ((e = zis.getNextEntry()) != null) {
                            String n = e.getName();
                            if (n.contains("..")) throw new java.io.IOException("bad zip entry");
                            if (n.endsWith(".bin")) hasSave = true;
                        }
                    }
                    if (!hasSave) throw new java.io.IOException("no save .bin in zip");
                    // backup current save first
                    File backup = new File(userDir(this), "save-backup-" + System.currentTimeMillis() + ".zip");
                    try (java.io.FileOutputStream fos = new java.io.FileOutputStream(backup);
                         java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(fos)) {
                        zipDir(saveDir(this), saveDir(this), zos);
                    }
                    try (java.io.InputStream in = getContentResolver().openInputStream(uri);
                         java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(in)) {
                        java.util.zip.ZipEntry e; byte[] buf = new byte[65536];
                        while ((e = zis.getNextEntry()) != null) {
                            if (e.isDirectory()) continue;
                            File out = new File(saveDir(this), e.getName());
                            out.getParentFile().mkdirs();
                            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(out)) {
                                int n; while ((n = zis.read(buf)) > 0) fos.write(buf, 0, n);
                            }
                        }
                    }
                    ui.post(() -> { status.setVisibility(View.VISIBLE); status.setText("Save imported (backup kept)"); });
                } catch (Exception e) {
                    ui.post(() -> { status.setVisibility(View.VISIBLE); status.setText("Save import failed: " + e.getMessage()); });
                }
            }, "save-import").start();
            return;
        }
        if (req == EXPORT_LOG && res == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            new Thread(() -> {
                try {
                    byte[] payload = buildExportLog().getBytes(StandardCharsets.UTF_8);
                    try (java.io.OutputStream os = getContentResolver().openOutputStream(uri, "wt")) {
                        if (os == null) throw new java.io.IOException("openOutputStream returned null");
                        os.write(payload);
                        os.flush();
                    }
                    int kb = Math.max(1, (payload.length + 1023) / 1024);
                    ui.post(() -> status.setText(getString(R.string.status_log_exported, kb)));
                } catch (Exception e) {
                    ui.post(() -> status.setText(getString(R.string.status_log_export_failed, String.valueOf(e.getMessage()))));
                }
            }, "log-export").start();
            return;
        }
        if (req == PICK_DRIVER && res == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            new Thread(() -> {
                try {
                    VulkanDriverManager.CustomDriver drv = VulkanDriverManager.importUri(this, uri);
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putString(VulkanDriverManager.PREF_DRIVER_MODE, "custom:" + drv.id).apply();
                    ui.post(() -> {
                        updateSettingButtons();
                        status.setText(getString(R.string.drv_imported, drv.name));
                    });
                } catch (Exception e) {
                    ui.post(() -> status.setText(getString(R.string.drv_import_failed, String.valueOf(e.getMessage()))));
                }
            }, "drv-import").start();
            return;
        }
        if (req == PICK_PACK && res == RESULT_OK && data != null && data.getData() != null) {
            Uri doc = data.getData();
            try {
                packFd = getContentResolver().openFileDescriptor(doc, "r");
                if (packFd == null) { status.setText(R.string.status_pack_unreadable); return; }
                unpack(null, () -> {
                    try { android.provider.DocumentsContract.deleteDocument(getContentResolver(), doc); } catch (Exception ignored) { }
                });
            } catch (Exception e) {
                status.setText(getString(R.string.status_pack_unreadable_err, String.valueOf(e.getMessage())));
            }
            return;
        }
        if (req != PICK_FOLDER || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri tree = data.getData();
        setBusy(true);
        File dest = bestImportDir(this);
        importer = new GameImporter(this, dest, (file, done, total, bps) -> ui.post(() -> {
            bar.setProgress(total > 0 ? (int) (done * 1000 / total) : 0);
            String rate = bps > 0 ? String.format(Locale.ROOT, " (%.0f MB/s)", bps / 1e6) : "";
            status.setText(getString(R.string.progress_copying, file, done / 1e9, total / 1e9, rate));
        }));
        new Thread(() -> {
            GameImporter.Result r = importer.importTree(tree);
            ui.post(() -> {
                importer = null;
                setBusy(false);
                refresh();
                if (!r.ok || !GameImporter.installed(gameDir(this))) status.setText(r.message);
                else status.setText(getString(R.string.status_ready_to_play, r.message));
            });
        }, "import").start();
    }

    /** Angled red/black top-right stats panels (user design image). */
    class StatsPanelView extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final java.util.ArrayDeque<Float> fpsHist = new java.util.ArrayDeque<>();
        private int fps = -1, cpu = -1, gpu = -1, ping = -1, batt = -1, ramPct = -1;
        private float cpuT = -1, gpuT = -1, battT = -1, ramUsed = -1, ramTotal = -1;
        private long lastCpuTotal = -1, lastCpuIdle = -1;
        private int frameCount = 0; private long frameStart = 0;
        private final Handler h = new Handler(Looper.getMainLooper());
        StatsPanelView(android.content.Context c) { super(c); setClickable(false); }
        private boolean started = false;
        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); start(); }
        void start() {
            if (started) return; started = true;
            /* No per-frame Choreographer: it forced 120 Hz layout passes
               (requestLayout spam + heat). FPS panel shows display refresh. */
            try { fps = Math.round(getWindowManager().getDefaultDisplay().getRefreshRate()); } catch (Throwable ignored) { }
            h.post(new Runnable() {
                @Override public void run() { poll(); invalidate(); h.postDelayed(this, 1000); }
            });
            new Thread(() -> {
                while (true) {
                    try {
                        int best = -1;
                        for (String[] ep : new String[][]{{"8.8.8.8","53"},{"1.1.1.1","443"}}) {
                            try (java.net.Socket sk = new java.net.Socket()) {
                                long t0 = System.currentTimeMillis();
                                sk.connect(new java.net.InetSocketAddress(ep[0], Integer.parseInt(ep[1])), 2000);
                                int ms = (int) Math.max(1, System.currentTimeMillis() - t0);
                                if (best < 0 || ms < best) best = ms;
                                break;
                            } catch (Throwable ignored) { }
                        }
                        ping = best;
                    } catch (Throwable e) { ping = -1; }
                    try { Thread.sleep(5000); } catch (Throwable e) { return; }
                }
            }).start();
        }
        private String readLine(String path) {
            try (BufferedReader r = new BufferedReader(new java.io.FileReader(path))) {
                return r.readLine();
            } catch (Throwable e) { return null; }
        }
        private float zoneTemp(String kind) {
            try {
                File[] zones = new File("/sys/class/thermal").listFiles();
                if (zones == null) return -1;
                for (File z : zones) {
                    if (!z.getName().startsWith("thermal_zone")) continue;
                    String type = readLine(new File(z, "type").getPath());
                    if (type == null || !type.toLowerCase().contains(kind)) continue;
                    String v = readLine(new File(z, "temp").getPath());
                    if (v == null) continue;
                    float t = Float.parseFloat(v.trim());
                    if (t > 1000) t /= 1000f;
                    if (t > 0 && t < 130) return t;
                }
            } catch (Throwable ignored) { }
            return -1;
        }
        private void poll() {
            try {
                String line = readLine("/proc/self/stat");
                if (line != null) {
                    String[] f = line.substring(line.lastIndexOf(')') + 2).split(" ");
                    long ticks = Long.parseLong(f[11]) + Long.parseLong(f[12]);
                    long nowMs = android.os.SystemClock.uptimeMillis();
                    if (lastCpuTotal >= 0 && nowMs > lastCpuIdle)
                        cpu = (int) Math.max(0, Math.min(100,
                            (ticks - lastCpuTotal) * 10.0 / (nowMs - lastCpuIdle)
                            / Runtime.getRuntime().availableProcessors() * 100));
                    lastCpuTotal = ticks; lastCpuIdle = nowMs;
                }
            } catch (Throwable ignored) { }
            gpu = -1;
            try {
                if (loadNativeForStats()) gpu = nativeGpuPercent();
            } catch (Throwable ignored) { gpu = -1; }
            if (gpu < 0) {
                for (String path : new String[]{"/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
                        "/sys/class/kgsl/kgsl-3d0/devfreq/gpu_load", "/sys/kernel/gpu/gpu_busy"}) {
                    String v = readLine(path);
                    if (v == null) continue;
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)").matcher(v);
                    if (m.find()) { gpu = Math.max(0, Math.min(100, Integer.parseInt(m.group(1)))); break; }
                }
            }
            cpuT = zoneTemp("cpu"); gpuT = zoneTemp("gpu");
            try {
                android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
                android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                ramTotal = mi.totalMem / 1073741824f;
                ramUsed = (mi.totalMem - mi.availMem) / 1073741824f;
                ramPct = Math.round(ramUsed * 100 / ramTotal);
            } catch (Throwable ignored) { }
            try {
                android.content.Intent bi = registerReceiver(null,
                    new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
                if (bi != null) {
                    int lvl = bi.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
                    int scl = bi.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1);
                    if (lvl >= 0 && scl > 0) batt = Math.round(lvl * 100f / scl);
                    battT = bi.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, -1) / 10f;
                }
            } catch (Throwable ignored) { }
        }
        private void panel(Canvas c, float x, float y, float w, float hh, float cut) {
            Path path = new Path();
            path.moveTo(x + cut, y); path.lineTo(x + w, y); path.lineTo(x + w - cut, y + hh);
            path.lineTo(x, y + hh); path.close();
            fill.setStyle(Paint.Style.FILL); fill.setColor(Color.argb(215, 12, 8, 12));
            c.drawPath(path, fill);
            stroke.setStyle(Paint.Style.STROKE); stroke.setStrokeWidth(dp(1));
            stroke.setColor(Color.argb(255, 255, 45, 70));
            c.drawPath(path, stroke);
        }
        private void txt(Canvas c, String s, float x, float y, float sp, int color, boolean bold) {
            text.setColor(color); text.setTextSize(sp * getResources().getDisplayMetrics().scaledDensity);
            text.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            c.drawText(s, x, y, text);
        }
        private String pct(int v) { return v >= 0 ? v + "%" : "--%"; }
        private String tmp(float v) { return v > 0 ? String.format(Locale.US, "%.0f\u00B0C", v) : "--\u00B0C"; }
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            float u = dp(1);
            /* FPS panel + graph */
            panel(c, 0, 0, 104*u, 52*u, 14*u);
            txt(c, fps >= 0 ? String.valueOf(fps) : "--", 16*u, 30*u, 24, Color.WHITE, true);
            txt(c, "FPS", 62*u, 30*u, 11, Color.WHITE, true);
            stroke.setColor(Color.rgb(255, 45, 70)); stroke.setStrokeWidth(1.6f*u);
            float gx = 14*u, gy = 46*u, gw = 78*u;
            Float prev = null; int i = 0;
            for (Float v : fpsHist) {
                float px = gx + gw * i / 23f;
                float py = gy - Math.min(12*u, v / 120f * 12*u);
                if (prev != null) c.drawLine(gx + gw * (i-1) / 23f, prev, px, py, stroke);
                prev = py; i++;
            }
            /* CPU/GPU panel */
            panel(c, 108*u, 0, 142*u, 52*u, 14*u);
            txt(c, "CPU: " + pct(cpu) + " @ " + tmp(cpuT), 126*u, 22*u, 12, Color.WHITE, true);
            txt(c, "GPU: " + pct(gpu) + " @ " + tmp(gpuT), 126*u, 40*u, 12, Color.WHITE, true);
            /* Ping panel */
            panel(c, 254*u, 0, 94*u, 52*u, 14*u);
            txt(c, "PING: " + (ping >= 0 ? ping + " ms" : "-- ms"), 268*u, 24*u, 12, Color.WHITE, true);
            txt(c, "\u224B", 292*u, 44*u, 16, Color.rgb(255, 90, 110), true);
            /* RAM panel */
            panel(c, 108*u, 56*u, 142*u, 30*u, 12*u);
            txt(c, ramTotal > 0 ? String.format(Locale.US, "RAM: %.1f GB / %.0f GB", ramUsed, ramTotal) : "RAM: --",
                    124*u, 76*u, 11, Color.WHITE, true);
            /* Battery panel */
            panel(c, 254*u, 56*u, 94*u, 30*u, 12*u);
            txt(c, "BAT: " + pct(batt) + "  " + tmp(battT), 266*u, 76*u, 11, Color.WHITE, true);
            /* RAM % bar */
            panel(c, 108*u, 90*u, 142*u, 30*u, 12*u);
            txt(c, "RAM: " + pct(ramPct), 140*u, 106*u, 11, Color.WHITE, true);
            fill.setColor(Color.argb(90, 255, 255, 255));
            c.drawRect(126*u, 110*u, 226*u, 114*u, fill);
            if (ramPct >= 0) {
                fill.setColor(Color.rgb(255, 45, 70));
                c.drawRect(126*u, 110*u, 126*u + ramPct, 114*u, fill);
            }
            /* Time panel */
            panel(c, 254*u, 90*u, 94*u, 30*u, 12*u);
            String clock = new java.text.SimpleDateFormat("HH:mm", Locale.US).format(new java.util.Date());
            txt(c, clock, 282*u, 112*u, 16, Color.WHITE, true);
        }
    }

}
