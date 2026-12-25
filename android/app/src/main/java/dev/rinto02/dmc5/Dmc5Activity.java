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
import android.widget.LinearLayout;
import android.widget.ProgressBar;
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
    private long bootStartMs = 0;
    private boolean bootStuckLogged = false;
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
                if (bootStartMs == 0) bootStartMs = System.currentTimeMillis();
                long bootElapsedS = (System.currentTimeMillis() - bootStartMs) / 1000;
                if (bootElapsedS >= 30) {
                    /* v0.4.10: never infinity-wait silently. Say it is stuck,
                     * keep polling in case presents start, log once. */
                    if (!bootStuckLogged) {
                        bootStuckLogged = true;
                        Log.e("DevilMayCry5", "[boot] STUCK no presents after " + bootElapsedS
                                + "s compiled_new=" + comp + " cached=" + cached);
                    }
                    bootSubView.setText("Still starting after " + bootElapsedS
                            + "s \u2014 no frame yet (JIT " + comp + " new, " + cached
                            + " cached). If this stays, export the LOG.");
                    bootHandler.postDelayed(this, 1000);
                    return;
                }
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
        int fpsCap = (in != null && in.hasExtra("fps_cap")) ? in.getIntExtra("fps_cap", 60)
                : Integer.parseInt(prefs.getString("fps_cap", "60"));
        if (fpsCap != 0 && fpsCap != 30 && fpsCap != 60 && fpsCap != 90 && fpsCap != 120) fpsCap = 60;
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

        /* Exact 16:9 render resolution: device-aspect sizes (1600x740) made the
           game's PCResolution index point at 1920x1080, so swapchain and surface
           mismatched and the screen stayed black while presents ran. */
        String resMode = (in != null && in.hasExtra("res_mode")) ? in.getStringExtra("res_mode") : prefs.getString("res_mode", "720");
        if (!"native".equals(resMode)) {
            int selW = "540".equals(resMode) ? 960 : "900".equals(resMode) ? 1600 : "1080".equals(resMode) ? 1920 : 1280;
            int selH = selW * 9 / 16;
            int scale = (in != null && in.hasExtra("render_scale")) ? in.getIntExtra("render_scale", 85)
                    : Integer.parseInt(prefs.getString("render_scale", "85"));
            if (scale != 100 && scale != 85 && scale != 70) scale = 85;
            /* Render Scale: internal backbuffer = selected x scale (GPU pressure
               down ~28% at 85, ~51% at 70 vs selected; compositor upscales). */
            int rawW = Math.max(320, (selW * scale / 100) & ~1);
            int rawH = Math.max(180, (selH * scale / 100) & ~1);
            /* Snap to a standard display mode the game enumerates. A raw
               1360x764 backbuffer is not in RE Engine's resolution list, so
               the game kept a 1920x1080 viewport and the splash/game image
               was zoomed and cropped bottom-right (v0.4.6 screenshot).
               Nearest standard 16:9 mode (1600x900@85 -> 1366x768) keeps
               window/config/swapchain/viewport all the same size. */
            int[][] std = {{640,360},{800,450},{854,480},{960,540},{1024,576},
                    {1152,648},{1280,720},{1366,768},{1600,900},{1920,1080}};
            int sw = rawW, sh = rawH; long best = Long.MAX_VALUE;
            for (int[] m : std) {
                if (m[0] > selW || m[1] > selH) continue;
                long d = Math.abs((long)m[0]*m[1] - (long)rawW*rawH);
                if (d < best) { best = d; sw = m[0]; sh = m[1]; }
            }
            nativeSetenv("W64_RENDER_SCALE", String.valueOf(scale));
            nativeSetenv("W64_SELECTED_SIZE", selW + "x" + selH);
            Log.i("DevilMayCry5", "[render] selected " + selW + "x" + selH + " scale=" + scale
                    + " backbuffer " + sw + "x" + sh + " raw=" + rawW + "x" + rawH
                    + " snapped=standard res_mode=" + resMode);
            mSurface.setLayoutParams(new RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            mSurface.getHolder().setFixedSize(sw, sh);
            nativeSetenv("W64_RENDER_SIZE", sw + "x" + sh);
        }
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
