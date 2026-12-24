package dev.rinto02.dmc5;

import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.RelativeLayout;
import android.widget.TextView;

import org.libsdl.app.SDLActivity;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * Runs Devil May Cry 5 via clean-room Cranelift Lazy JIT:
 * SDL3 hosts the Vulkan surface, input and audio; libmain.so hosts the Win64 runtime,
 * Cranelift ARM64 JIT, WASAPI audio sink, libadrenotools Vulkan loader, and Direct3D 11 via DXVK Native.
 */
public class Dmc5Activity extends SDLActivity {
    private PadView padView;
    private LinearLayout optPanel;
    private final java.util.Map<String, Button> optBtns = new java.util.HashMap<>();
    private long lastBackMs = 0;
    private TextView hudView;
    private long hudLastPresents = -1, hudLastTime = 0;
    private boolean hudKgslLogged = false;
    /* Adreno KGSL counters, readable without root on many devices; -1 = unavailable, never faked. */
    private int hudGpuPercent() {
        String[] paths = {"/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
                          "/sys/class/kgsl/kgsl-3d0/devfreq/gpu_load",
                          "/sys/kernel/gpu/gpu_busy"};
        for (String path : paths) {
            try {
                java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(path));
                String line = r.readLine(); r.close();
                if (line == null) continue;
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)").matcher(line);
                if (m.find()) {
                    int v = Integer.parseInt(m.group(1));
                    if (!hudKgslLogged) { hudKgslLogged = true; Log.i("DevilMayCry5", "[hud] kgsl available path=" + path); }
                    return Math.max(0, Math.min(100, v));
                }
            } catch (Throwable ignored) { }
        }
        if (!hudKgslLogged) { hudKgslLogged = true; Log.i("DevilMayCry5", "[hud] kgsl unavailable, fps only"); }
        return -1;
    }
    private final Handler hudHandler = new Handler(Looper.getMainLooper());
    private final Runnable hudPoll = new Runnable() {
        @Override public void run() {
            if (hudView == null) return;
            try {
                long[] st = nativeBootStats();
                long now = System.nanoTime();
                if (st != null && st.length >= 3) {
                    if (hudLastPresents >= 0 && now > hudLastTime) {
                        double dt = (now - hudLastTime) / 1e9;
                        double fps = (st[2] - hudLastPresents) / dt;
                        int gpu = (st.length >= 4 && st[3] >= 0) ? (int) st[3] : hudGpuPercent();
                        if (gpu >= 0 && !hudKgslLogged) { hudKgslLogged = true;
                            Log.i("DevilMayCry5", "[hud] kgsl memstore gpu=" + gpu + "%"); }
                        int cpu = hudCpuPercent();
                        float batt = hudBattTemp();
                        int battPct = hudBattPercent();
                        /* 1-line slim GameHub-style pill, top-right; values real or --, never faked. */
                        String hb = String.format(java.util.Locale.US, "%.0f FPS", fps)
                            + " | CPU " + (cpu >= 0 ? cpu + "%" : "--%")
                            + " | GPU " + (gpu >= 0 ? gpu + "%" : "--%")
                            + " | " + (battPct >= 0 ? battPct + "%" : "--%")
                            + " | " + (batt > 0 ? String.format(java.util.Locale.US, "%.0f\u00B0C", batt) : "--\u00B0C");
                        hudView.setText(hb);
                    }
                    hudLastPresents = st[2]; hudLastTime = now;
                }
            } catch (Throwable ignored) { }
            hudHandler.postDelayed(this, 500);
        }
    };
    private long hudLastCpuTicks = -1, hudLastCpuTime = 0;
    private int hudCpuPercent() {
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/self/stat"));
            String line = r.readLine(); r.close();
            String[] f = line.substring(line.lastIndexOf(')') + 2).split(" ");
            long ticks = Long.parseLong(f[11]) + Long.parseLong(f[12]); /* utime+stime */
            long now = System.nanoTime();
            int pct = -1;
            if (hudLastCpuTicks >= 0 && now > hudLastCpuTime) {
                double dt = (now - hudLastCpuTime) / 1e9;
                pct = (int) Math.min(100, Math.max(0, (ticks - hudLastCpuTicks) / 100.0 / dt
                        / Runtime.getRuntime().availableProcessors() * 100));
            }
            hudLastCpuTicks = ticks; hudLastCpuTime = now;
            return pct;
        } catch (Throwable ignored) { return -1; }
    }
    private float hudZoneTemp(String kind) {
        try {
            java.io.File dir = new java.io.File("/sys/class/thermal");
            java.io.File[] zones = dir.listFiles();
            if (zones == null) return -1;
            for (java.io.File z : zones) {
                if (!z.getName().startsWith("thermal_zone")) continue;
                String type = readFirstLine(new java.io.File(z, "type"));
                if (type == null || !type.toLowerCase().contains(kind)) continue;
                String v = readFirstLine(new java.io.File(z, "temp"));
                if (v == null) continue;
                float t = Float.parseFloat(v.trim());
                if (t > 1000) t /= 1000f;
                if (t > 0 && t < 130) return t;
            }
        } catch (Throwable ignored) { }
        return -1;
    }
    private String readFirstLine(java.io.File f) {
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f));
            String l = r.readLine(); r.close(); return l;
        } catch (Throwable ignored) { return null; }
    }
    private float hudBattTemp() {
        try {
            android.content.Intent i = registerReceiver(null,
                new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
            if (i != null) return i.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, -1) / 10f;
        } catch (Throwable ignored) { }
        return -1;
    }
    private int hudBattPercent() {
        try {
            android.content.Intent i = registerReceiver(null,
                new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
            if (i != null) {
                int level = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
                int scale = i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1);
                if (level >= 0 && scale > 0) return Math.round(level * 100f / scale);
            }
        } catch (Throwable ignored) { }
        return -1;
    }
    private LinearLayout bootOverlay;
    private TextView bootTitleView, bootSubView;
    private final Handler bootHandler = new Handler(Looper.getMainLooper());
    private final Runnable bootPoll = new Runnable() {
        @Override public void run() {
            if (bootOverlay == null) return;
            long[] st = null;
            try { st = nativeBootStats(); } catch (Throwable ignored) { }
            if (st != null && st.length >= 3) {
                if (st[2] > 0) {
                    bootOverlay.setVisibility(View.GONE);
                    return;
                }
                long comp = st[0], cached = st[1];
                if (comp > 0) {
                    bootSubView.setText(getString(R.string.boot_jit_compiling, comp, cached));
                } else if (cached > 0) {
                    bootSubView.setText(getString(R.string.boot_jit_cached, cached));
                }
            }
            bootHandler.postDelayed(this, 400);
        }
    };

    @Override protected String[] getLibraries() {
        return new String[] { "SDL3", "main" };
    }

    static boolean hasBundledAot(android.content.Context ctx) {
        try {
            String[] list = ctx.getAssets().list("aot");
            if (list != null) {
                for (String f : list) {
                    if (f != null && f.endsWith(".bin")) return true;
                }
            }
        } catch (Throwable ignored) { }
        return false;
    }

    static void seedBundledAotCache(android.content.Context ctx, File cacheDir) {
        if (ctx == null || cacheDir == null) return;
        try {
            String[] list = ctx.getAssets().list("aot");
            if (list == null || list.length == 0) return;
            if (!cacheDir.exists()) cacheDir.mkdirs();
            byte[] buf = new byte[262144];
            for (String name : list) {
                if (name == null || !name.endsWith(".bin")) continue;
                File out = new File(cacheDir, name);
                long assetLen = -1;
                try (android.content.res.AssetFileDescriptor afd = ctx.getAssets().openFd("aot/" + name)) {
                    assetLen = afd.getLength();
                } catch (Throwable ignored) { }
                if (out.exists() && assetLen > 0 && out.length() >= assetLen) continue;
                File tmp = new File(cacheDir, name + ".tmp");
                try (InputStream is = ctx.getAssets().open("aot/" + name);
                     FileOutputStream fos = new FileOutputStream(tmp)) {
                    int n;
                    while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
                }
                if (out.exists()) out.delete();
                if (tmp.renameTo(out)) {
                    Log.i("DevilMayCry5", "Seeded bundled ARM64 AOT bundle: " + out.getName() + " (" + (out.length() >> 20) + " MiB)");
                }
            }
        } catch (Throwable t) {
            Log.w("DevilMayCry5", "seedBundledAotCache failed: " + t);
        }
    }

    @Override protected String[] getArguments() {
        String g = getIntent() != null ? getIntent().getStringExtra("game_dir") : null;
        String u = getIntent() != null ? getIntent().getStringExtra("user_dir") : null;
        String userPath = u != null ? u : Launcher.userDir(this).getAbsolutePath();
        seedBundledAotCache(this, new File(userPath, "jit_cache"));
        return new String[] {
            g != null ? g : Launcher.gameDir(this).getAbsolutePath(),
            userPath
        };
    }

    static native void nativeSetPad(int buttons, int lt, int rt, int lx, int ly, int rx, int ry);
    static native void nativeTap(float x, float y);
    static native void nativeLook(float dx, float dy);
    static native void nativeKey(int vk, boolean down);
    static native long[] nativeBootStats();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (mSurface == null) return;
        android.content.Intent in = getIntent();
        SharedPreferences prefs = getSharedPreferences(Launcher.PREFS, MODE_PRIVATE);
        if (mLayout != null) {
            padView = new PadView(this);
            mLayout.addView(padView,
                    new RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            setupGamepadWatch();

            /* HUD: approved concept — 1-line slim GameHub-style pill, top-right:
               "50 FPS | CPU 48% | GPU 86% | 69% | 41°C". Dark translucent,
               readable; all sizes in dp for high-density screens. */
            float hudDensity = getResources().getDisplayMetrics().density;
            hudView = new TextView(this);
            hudView.setText("-- FPS | CPU --% | GPU --% | --% | --\u00B0C");
            hudView.setTypeface(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD);
            hudView.setTextColor(Color.argb(255, 255, 255, 255));
            hudView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13);
            hudView.setLetterSpacing(0.02f);
            hudView.setIncludeFontPadding(false);
            hudView.setGravity(Gravity.CENTER);
            hudView.setSingleLine(true);
            hudView.setShadowLayer(2f, 0f, 1f, Color.argb(200, 0, 0, 0));
            hudView.setPadding(Math.round(13 * hudDensity), Math.round(7 * hudDensity),
                               Math.round(13 * hudDensity), Math.round(7 * hudDensity));
            GradientDrawable hudPill = new GradientDrawable();
            hudPill.setShape(GradientDrawable.RECTANGLE);
            hudPill.setCornerRadius(999 * hudDensity);
            hudPill.setColor(Color.argb(235, 15, 20, 28));
            hudPill.setStroke(Math.max(1, Math.round(hudDensity)), Color.argb(41, 255, 255, 255));
            hudView.setBackground(hudPill);
            hudView.setClickable(false);
            hudView.setFocusable(false);
            RelativeLayout.LayoutParams hudLp = new RelativeLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hudLp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
            hudLp.addRule(RelativeLayout.ALIGN_PARENT_RIGHT);
            int hudMargin = Math.round(14 * hudDensity);
            hudLp.setMargins(0, hudMargin, hudMargin, 0);
            mLayout.addView(hudView, hudLp);
            Log.i("DevilMayCry5", "[hud] enabled slim pill top-right fps/cpu/gpu/batt/temp");
            hudHandler.postDelayed(hudPoll, 500);
            buildInGameOptions();

            /* Non-blocking first-boot JIT compilation indicator; hides automatically on first Vulkan Present */
            bootOverlay = new LinearLayout(this);
            bootOverlay.setOrientation(LinearLayout.HORIZONTAL);
            bootOverlay.setGravity(Gravity.CENTER_VERTICAL);
            bootOverlay.setClickable(false);
            bootOverlay.setFocusable(false);
            int padH = Math.round(18 * getResources().getDisplayMetrics().density);
            int padV = Math.round(12 * getResources().getDisplayMetrics().density);
            bootOverlay.setPadding(padH, padV, padH, padV);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.argb(205, 14, 16, 22));
            bg.setCornerRadius(14 * getResources().getDisplayMetrics().density);
            bg.setStroke(2, Color.argb(120, 218, 56, 58));
            bootOverlay.setBackground(bg);

            ProgressBar spinner = new ProgressBar(this);
            int spSize = Math.round(28 * getResources().getDisplayMetrics().density);
            LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(spSize, spSize);
            spLp.rightMargin = Math.round(14 * getResources().getDisplayMetrics().density);
            bootOverlay.addView(spinner, spLp);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            bootTitleView = new TextView(this);
            bootTitleView.setText(R.string.boot_jit_title);
            bootTitleView.setTextColor(Color.WHITE);
            bootTitleView.setTextSize(14f);
            bootSubView = new TextView(this);
            bootSubView.setText(R.string.boot_jit_init);
            bootSubView.setTextColor(Color.argb(210, 200, 205, 215));
            bootSubView.setTextSize(12f);
            col.addView(bootTitleView);
            col.addView(bootSubView);
            bootOverlay.addView(col);

            RelativeLayout.LayoutParams olp = new RelativeLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            olp.addRule(RelativeLayout.CENTER_IN_PARENT);
            mLayout.addView(bootOverlay, olp);
            bootHandler.postDelayed(bootPoll, 500);
        }

        /* Accessible saves in Android/media/<pkg>/saves */
        String saveDir = (in != null && in.hasExtra("save_dir")) ? in.getStringExtra("save_dir") : Launcher.saveDir(this).getAbsolutePath();
        nativeSetenv("W64_SAVEDIR", saveDir);

        /* FPS cap from launcher Options (30/60/90/120/Unlimited=0, default 120) */
        int fpsCap = (in != null && in.hasExtra("fps_cap")) ? in.getIntExtra("fps_cap", 120)
                : Integer.parseInt(prefs.getString("fps_cap", "120"));
        if (fpsCap != 0 && fpsCap != 30 && fpsCap != 60 && fpsCap != 90 && fpsCap != 120) fpsCap = 120;
        String gfxPreset = (in != null && in.hasExtra("gfx_preset")) ? in.getStringExtra("gfx_preset")
                : prefs.getString("gfx_preset", "low");
        nativeSetenv("W64_GFX_PRESET", gfxPreset);
        Log.i("DevilMayCry5", "[gfx] preset=" + gfxPreset + " (dmc5config.ini reseeded if changed)");
        nativeSetenv("W64_FPS_CAP", String.valueOf(fpsCap));
        Log.i("DevilMayCry5", "[fps] cap=" + fpsCap + (fpsCap == 0 ? " (unlimited)" : ""));
        android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
        /* Most 120 Hz OLED panels reject 30 Hz and fall back to 120 Hz; request 60 Hz (exact 2x divider) for 30 FPS. */
        lp.preferredRefreshRate = (fpsCap == 0) ? 120f : (fpsCap <= 30) ? 60f : (float) fpsCap;
        getWindow().setAttributes(lp);

        /* Vulkan driver selection (Auto / Bundled Turnip / System / Custom .zip/.so) */
        File vkTmp = new File(getCacheDir(), "adrenotools");
        vkTmp.mkdirs();
        nativeSetenv("DMC5_VK_TEMP_DIR", vkTmp.getAbsolutePath());
        File mesaCache = new File(getCacheDir(), "mesa_cache");
        mesaCache.mkdirs();
        nativeSetenv("DMC5_MESA_CACHE_DIR", mesaCache.getAbsolutePath());
        String vkMode = (in != null && in.hasExtra("vk_driver")) ? in.getStringExtra("vk_driver") : null;
        if ("custom".equals(vkMode)) {
            nativeSetenv("DMC5_VK_DRIVER", "custom");
            nativeSetenv("DMC5_VK_DRIVER_DIR", in.getStringExtra("vk_dir"));
            nativeSetenv("DMC5_VK_DRIVER_LIB", in.getStringExtra("vk_lib"));
            nativeSetenv("DMC5_VK_DRIVER_NAME", in.getStringExtra("vk_name"));
        } else if (vkMode != null) {
            /* Clear stale custom env from an earlier launch in this process. */
            nativeSetenv("DMC5_VK_DRIVER_DIR", "");
            nativeSetenv("DMC5_VK_DRIVER_LIB", "");
            nativeSetenv("DMC5_VK_DRIVER_NAME", "");
            nativeSetenv("DMC5_VK_DRIVER", vkMode.startsWith("custom:") ? "auto" : vkMode);
        } else {
            VulkanDriverManager.CustomDriver cd = VulkanDriverManager.findSelected(this, prefs);
            if (cd != null) {
                nativeSetenv("DMC5_VK_DRIVER", "custom");
                nativeSetenv("DMC5_VK_DRIVER_DIR", cd.dirPath);
                nativeSetenv("DMC5_VK_DRIVER_LIB", cd.libName);
                nativeSetenv("DMC5_VK_DRIVER_NAME", cd.name);
            } else {
                nativeSetenv("DMC5_VK_DRIVER", prefs.getString(VulkanDriverManager.PREF_DRIVER_MODE, "auto"));
            }
        }

        /* Internal render resolution scaling (preserving exact device aspect ratio) */
        String resMode = (in != null && in.hasExtra("res_mode")) ? in.getStringExtra("res_mode") : prefs.getString("res_mode", "720");
        if (!"native".equals(resMode)) {
            int maxW = "540".equals(resMode) ? 960 : "900".equals(resMode) ? 1600 : "1080".equals(resMode) ? 1920 : 1280;
            DisplayMetrics dm = new DisplayMetrics();
            getWindowManager().getDefaultDisplay().getRealMetrics(dm);
            int w = Math.max(dm.widthPixels, dm.heightPixels), h = Math.min(dm.widthPixels, dm.heightPixels);
            if (w > maxW) {
                int sw = maxW, sh = Math.round((float) h * maxW / w / 4f) * 4;
                Log.i("DevilMayCry5", "render surface " + sw + "x" + sh + " (display " + w + "x" + h + ")");
                mSurface.setLayoutParams(new RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                mSurface.getHolder().setFixedSize(sw, sh);
                nativeSetenv("W64_RENDER_SIZE", sw + "x" + sh);
            }
        }
    }

    /* In-game Options overlay: same menu design as launcher — left panel,
       label + angled chip rows, game visible behind, red BACK plate.
       Graphics/Resolution/FPS/Driver persist to launcher prefs and apply
       next launch; Layout Editor applies immediately. */
    private int dpv(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
    private GradientDrawable plate(int fill, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dpv(8));
        g.setStroke(Math.max(1, dpv(1)), stroke);
        return g;
    }
    private Button chip(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(13f);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setBackground(plate(Color.argb(220, 10, 26, 38), Color.argb(220, 103, 232, 249)));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dpv(170), dpv(42));
        b.setLayoutParams(lp);
        return b;
    }
    private LinearLayout optRow(String label, Button b) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dpv(12), dpv(6), dpv(10), dpv(6));
        r.setBackground(plate(Color.argb(200, 6, 12, 20), Color.argb(120, 103, 232, 249)));
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(Color.WHITE);
        t.setTextSize(15f);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(b);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dpv(8);
        r.setLayoutParams(lp);
        return r;
    }
    private void refreshOptButtons() {
        SharedPreferences p = getSharedPreferences(Launcher.PREFS, MODE_PRIVATE);
        String g = p.getString("gfx_preset", "low");
        optBtns.get("gfx").setText("< " + g.substring(0, 1).toUpperCase() + g.substring(1) + " >");
        String r = p.getString("res_mode", "720");
        optBtns.get("res").setText("< " + ("540".equals(r) ? "960x540" : "900".equals(r)
                ? "1600x900" : "1080".equals(r) ? "1920x1080" : "1280x720") + " >");
        String f = p.getString("fps_cap", "120");
        optBtns.get("fps").setText("< " + ("0".equals(f) ? "Unlimited" : f + " FPS") + " >");
        VulkanDriverManager.CustomDriver cd = VulkanDriverManager.findSelected(this, p);
        String mode = p.getString(VulkanDriverManager.PREF_DRIVER_MODE, "auto");
        optBtns.get("drv").setText("< " + (cd != null ? cd.name
                : "turnip".equals(mode) ? "Turnip" : "system".equals(mode) ? "System" : "Auto") + " >");
    }
    private void cycleOpt(String key, String[] vals, String def) {
        SharedPreferences p = getSharedPreferences(Launcher.PREFS, MODE_PRIVATE);
        int idx = java.util.Arrays.asList(vals).indexOf(p.getString(key, def));
        String next = vals[(idx + 1) % vals.length];
        p.edit().putString(key, next).apply();
        Log.i("DevilMayCry5", "[ingame-options] " + key + "=" + next + " (apply next launch)");
        refreshOptButtons();
    }
    private void buildInGameOptions() {
        Button gear = chip("\u2699 OPTIONS", v -> {
            optPanel.setVisibility(optPanel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            if (optPanel.getVisibility() == View.VISIBLE) refreshOptButtons();
        });
        gear.setLayoutParams(new RelativeLayout.LayoutParams(dpv(132), dpv(40)));
        RelativeLayout.LayoutParams glp = (RelativeLayout.LayoutParams) gear.getLayoutParams();
        glp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        glp.addRule(RelativeLayout.CENTER_HORIZONTAL);
        glp.bottomMargin = dpv(10);
        mLayout.addView(gear, glp);

        optPanel = new LinearLayout(this);
        optPanel.setOrientation(LinearLayout.VERTICAL);
        optPanel.setPadding(dpv(18), dpv(16), dpv(18), dpv(14));
        optPanel.setBackground(plate(Color.argb(242, 8, 6, 14), Color.argb(255, 255, 45, 85)));
        optPanel.setVisibility(View.GONE);
        optPanel.setClickable(true);

        TextView title = new TextView(this);
        title.setText("OPTIONS");
        title.setTextColor(Color.WHITE);
        title.setTextSize(26f);
        title.setTypeface(android.graphics.Typeface.SERIF, android.graphics.Typeface.BOLD);
        optPanel.addView(title);
        TextView sub = new TextView(this);
        sub.setText("ANDROID PORT");
        sub.setTextColor(Color.argb(255, 103, 232, 249));
        sub.setTextSize(12f);
        sub.setLetterSpacing(0.3f);
        sub.setPadding(0, 0, 0, dpv(12));
        optPanel.addView(sub);

        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        optBtns.put("gfx", chip("", v -> cycleOpt("gfx_preset",
                new String[]{"low", "medium", "high"}, "low")));
        rows.addView(optRow("Graphics", optBtns.get("gfx")));
        optBtns.put("res", chip("", v -> cycleOpt("res_mode",
                new String[]{"540", "720", "900", "1080"}, "720")));
        rows.addView(optRow("Resolution", optBtns.get("res")));
        optBtns.put("fps", chip("", v -> cycleOpt("fps_cap",
                new String[]{"30", "60", "90", "120", "0"}, "120")));
        rows.addView(optRow("FPS Cap", optBtns.get("fps")));
        optBtns.put("drv", chip("", v -> {
            SharedPreferences p = getSharedPreferences(Launcher.PREFS, MODE_PRIVATE);
            java.util.List<String> modes = new java.util.ArrayList<>(
                    java.util.Arrays.asList("auto", "turnip", "system"));
            for (VulkanDriverManager.CustomDriver d : VulkanDriverManager.list(this))
                modes.add("custom:" + d.id);
            int idx = modes.indexOf(p.getString(VulkanDriverManager.PREF_DRIVER_MODE, "auto"));
            String next = modes.get((idx + 1) % modes.size());
            p.edit().putString(VulkanDriverManager.PREF_DRIVER_MODE, next).apply();
            Log.i("DevilMayCry5", "[ingame-options] driver=" + next + " (apply next launch)");
            refreshOptButtons();
        }));
        rows.addView(optRow("Driver", optBtns.get("drv")));

        Button layoutBtn = chip("Edit", v -> {
            if (padView != null) padView.setEditMode(true);
            android.widget.Toast.makeText(this,
                    "Drag buttons, then Done in Options", android.widget.Toast.LENGTH_SHORT).show();
        });
        rows.addView(optRow("Layout Editor", layoutBtn));
        LinearLayout editRow = new LinearLayout(this);
        editRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] editLabels = {"Size -", "Size +", "Opacity -", "Opacity +", "Reset", "Done"};
        for (String lb : editLabels) {
            Button eb = chip(lb, v -> {
                if (padView == null) return;
                if (lb.equals("Reset")) padView.resetLayout();
                else if (lb.equals("Size -")) padView.resizeSelected(0.9f);
                else if (lb.equals("Size +")) padView.resizeSelected(1.1f);
                else if (lb.equals("Opacity -")) padView.adjustOpacity(-0.1f);
                else if (lb.equals("Opacity +")) padView.adjustOpacity(0.1f);
                else padView.setEditMode(false);
            });
            eb.setLayoutParams(new LinearLayout.LayoutParams(0, dpv(40), 1f));
            eb.setTextSize(11f);
            editRow.addView(eb);
        }
        rows.addView(editRow);

        Button saveBtn = chip("Export", v -> {
            android.content.Intent i = new android.content.Intent(
                    android.content.Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
            i.setType("application/zip");
            i.putExtra(android.content.Intent.EXTRA_TITLE, "dmc5-save.zip");
            startActivityForResult(i, 77);
        });
        rows.addView(optRow("Save", saveBtn));

        TextView note = new TextView(this);
        note.setText("Graphics / Resolution / FPS / Driver apply next launch");
        note.setTextColor(Color.argb(200, 160, 190, 205));
        note.setTextSize(11f);
        note.setPadding(0, dpv(4), 0, dpv(8));
        rows.addView(note);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(rows);
        optPanel.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        Button back = chip("\u2190 BACK", v -> {
            if (padView != null) padView.setEditMode(false);
            optPanel.setVisibility(View.GONE);
        });
        back.setBackground(plate(Color.argb(235, 140, 10, 30), Color.argb(255, 255, 122, 149)));
        back.setLayoutParams(new LinearLayout.LayoutParams(dpv(150), dpv(44)));
        optPanel.addView(back);

        DisplayMetrics dm = getResources().getDisplayMetrics();
        RelativeLayout.LayoutParams plp = new RelativeLayout.LayoutParams(
                Math.round(Math.max(dm.widthPixels, dm.heightPixels) * 0.42f),
                ViewGroup.LayoutParams.MATCH_PARENT);
        plp.addRule(RelativeLayout.ALIGN_PARENT_LEFT);
        mLayout.addView(optPanel, plp);
        Log.i("DevilMayCry5", "[ingame-options] overlay ready left panel");
    }

    @Override protected void onActivityResult(int req, int res, android.content.Intent data) {
        super.onActivityResult(req, res, data);
        if (req != 77 || res != RESULT_OK || data == null || data.getData() == null) return;
        new Thread(() -> {
            try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(
                    getContentResolver().openOutputStream(data.getData()))) {
                File root = Launcher.saveDir(this);
                java.util.Deque<File> stack = new java.util.ArrayDeque<>();
                stack.push(root);
                while (!stack.isEmpty()) {
                    File f = stack.pop();
                    File[] kids = f.listFiles();
                    if (kids == null) continue;
                    for (File k : kids) {
                        if (k.isDirectory()) { stack.push(k); continue; }
                        zos.putNextEntry(new java.util.zip.ZipEntry(
                                root.toURI().relativize(k.toURI()).getPath()));
                        java.nio.file.Files.copy(k.toPath(), zos);
                        zos.closeEntry();
                    }
                }
                Log.i("DevilMayCry5", "[ingame-options] save exported");
            } catch (Exception e) {
                Log.w("DevilMayCry5", "[ingame-options] save export failed: " + e);
            }
        }).start();
    }

    /* Hardware gamepad: touch auto-hides while connected, returns on
       disconnect. No pad toggle option anywhere. */
    private boolean gamepadPresent() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null || d.isVirtual() || !d.isExternal()) continue;
            int src = d.getSources();
            /* SOURCE_JOYSTICK alone false-positives on built-in/virtual
               devices and hid touch with no pad connected. Real BT/USB
               pads are external and report SOURCE_GAMEPAD. */
            if ((src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) {
                Log.i("DevilMayCry5", "[pad] real gamepad: " + d.getName());
                return true;
            }
        }
        return false;
    }
    private Boolean lastPadState = null;
    private void applyGamepadState(String note) {
        boolean pad = gamepadPresent();
        if (padView != null) padView.setVisibility(pad ? View.GONE : View.VISIBLE);
        Log.i("DevilMayCry5", "[pad] gamepad=" + pad + " touch=" + (pad ? "hidden" : "visible"));
        boolean changed = lastPadState == null || lastPadState != pad;
        lastPadState = pad;
        if (note != null && changed && pad == note.startsWith("Gamepad connected"))
            android.widget.Toast.makeText(this, note, android.widget.Toast.LENGTH_SHORT).show();
    }
    private void setupGamepadWatch() {
        android.hardware.input.InputManager im =
                (android.hardware.input.InputManager) getSystemService(INPUT_SERVICE);
        if (im != null) im.registerInputDeviceListener(
            new android.hardware.input.InputManager.InputDeviceListener() {
                @Override public void onInputDeviceAdded(int id) {
                    InputDevice d = InputDevice.getDevice(id);
                    applyGamepadState("Gamepad connected" + (d != null ? ": " + d.getName() : "")
                            + " - touch hidden");
                }
                @Override public void onInputDeviceRemoved(int id) {
                    applyGamepadState("Gamepad disconnected - touch back");
                }
                @Override public void onInputDeviceChanged(int id) { applyGamepadState(null); }
            }, new Handler(Looper.getMainLooper()));
        applyGamepadState(null);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int kc = event.getKeyCode();
        if (kc == KeyEvent.KEYCODE_BACK) {
            if (optPanel != null && optPanel.getVisibility() == View.VISIBLE) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    if (padView != null) padView.setEditMode(false);
                    optPanel.setVisibility(View.GONE);
                }
                return true;
            }
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                long now = android.os.SystemClock.uptimeMillis();
                if (now - lastBackMs < 2000) {
                    Log.i("DevilMayCry5", "[back] double back -> exit game");
                    finish();
                    Process.killProcess(Process.myPid());
                }
                lastBackMs = now;
                android.widget.Toast.makeText(this, "Press back again to exit",
                        android.widget.Toast.LENGTH_SHORT).show();
                nativeKey(0x1B /* VK_ESCAPE */, true);
            } else if (event.getAction() == KeyEvent.ACTION_UP) {
                nativeKey(0x1B /* VK_ESCAPE */, false);
            }
            return true;
        }
        if (padView != null && event.getDeviceId() > 0
                && kc != KeyEvent.KEYCODE_VOLUME_UP && kc != KeyEvent.KEYCODE_VOLUME_DOWN && kc != KeyEvent.KEYCODE_VOLUME_MUTE) {
            InputDevice d = event.getDevice();
            if (d != null && ((d.getSources() & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                    || (d.getSources() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK)) {
                /* universal touch stays visible with hardware pad */
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (padView != null && event.getDeviceId() > 0
                && (event.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) {
            /* universal touch stays visible with hardware pad */
        }
        return super.dispatchGenericMotionEvent(event);
    }

    @Override protected void onDestroy() {
        bootHandler.removeCallbacks(bootPoll);
        super.onDestroy();
        /* Clean native process teardown so relaunch never hits SDL single-window state */
        Process.killProcess(Process.myPid());
    }
}
