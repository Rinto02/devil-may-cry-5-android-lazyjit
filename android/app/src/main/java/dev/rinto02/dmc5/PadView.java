package dev.rinto02.dmc5;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.SparseArray;
import android.view.MotionEvent;
import android.view.View;

/**
 * Simple playable universal touch layout for Devil May Cry 5.
 * Dual joystick: left LS movement with D-pad above it, right RS camera
 * joystick. Right: A/B/X/Y diamond above RS.
 * LB/LT top-left, RB/RT below the top-right HUD, START/SELECT top-centre.
 * Empty-area drag drives the right stick (camera); a short empty-area tap is
 * a mouse click. A and START also send Enter so Tips/menu screens advance
 * even if the game is listening to keyboard instead of XInput there.
 */
public class PadView extends View {
    static final int DPAD_UP = 0x1, DPAD_DOWN = 0x2, DPAD_LEFT = 0x4, DPAD_RIGHT = 0x8;
    static final int START = 0x10, BACK = 0x20, LS = 0x40, RS = 0x80, LB = 0x100, RB = 0x200;
    static final int A = 0x1000, B = 0x2000, X = 0x4000, Y = 0x8000;
    static final int LT = 1 << 16, RT = 1 << 17;
    private static final int VK_RETURN = 0x0D;

    private static final class Btn {
        final String label; final String sub; final int bits; final RectF r = new RectF();
        final boolean round; final int tint;
        Btn(String label, String sub, int bits, boolean round, int tint) {
            this.label = label; this.sub = sub; this.bits = bits; this.round = round; this.tint = tint;
        }
    }

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG),
            stroke = new Paint(Paint.ANTI_ALIAS_FLAG),
            text = new Paint(Paint.ANTI_ALIAS_FLAG);

    /* Index order is only for placement below. */
    private final Btn[] btns = {
        new Btn("Y", "SWORD", Y, true, 0xFFFFC94D),       // 0
        new Btn("X", "GUN", X, true, 0xFF7FD4E8),         // 1
        new Btn("B", "STYLE", B, true, 0xFFFF6A6A),       // 2
        new Btn("A", "JUMP / OK", A, true, 0xFF7FE8A8),   // 3
        new Btn("LB", "DT", LB, false, 0xFFB45CFF),       // 4
        new Btn("LT", "LOCK", LT, false, 0xFF7FD4E8),     // 5
        new Btn("RB", "DODGE", RB, false, 0xFFB8C4D4),    // 6
        new Btn("RT", "WEAPON", RT, false, 0xFF7FD4E8),   // 7
        new Btn("R3", "", RS, true, 0xFFB8C4D4),          // 8 (right stick click)
        new Btn("L3", "", LS, true, 0xFF7FD4E8),          // 9 (left stick click)
        new Btn("\u25B2", "", DPAD_UP, false, 0xFFB8C4D4),    // 10
        new Btn("\u25BC", "", DPAD_DOWN, false, 0xFFB8C4D4),  // 11
        new Btn("\u25C0", "", DPAD_LEFT, false, 0xFFB8C4D4),  // 12
        new Btn("\u25B6", "", DPAD_RIGHT, false, 0xFFB8C4D4), // 13
        new Btn("START", "", START, false, 0xFFB8C4D4),   // 14
        new Btn("SELECT", "", BACK, false, 0xFFB8C4D4),   // 15
    };

    private final SparseArray<Integer> owner = new SparseArray<>();
    private float stickCx, stickCy, stickR, lx, ly, rx, ry;
    private float rsCx, rsCy, rsR;
    private float dragX0, dragY0, dragX, dragY;
    private long dragT0;
    private boolean dragMoved;
    private int held;
    /* Custom layout editor state, persisted in SharedPreferences. */
    private boolean editMode;
    private int selected = -99;
    private float opacity = 0.95f;
    private final float[] defW = new float[16], defH = new float[16];
    private float defStickR, defRsR;
    private SharedPreferences prefs() {
        return getContext().getSharedPreferences("dmc5re2jit", Context.MODE_PRIVATE);
    }
    public void setEditMode(boolean e) { editMode = e; invalidate(); }
    public void resetLayout() {
        SharedPreferences.Editor ed = prefs().edit();
        for (String k : prefs().getAll().keySet()) if (k.startsWith("pad_")) ed.remove(k);
        ed.apply(); opacity = 0.95f;
        if (getWidth() > 0) onSizeChanged(getWidth(), getHeight(), 0, 0);
        invalidate();
    }
    public void resizeSelected(float f) {
        if (selected == -99 || getWidth() == 0) return;
        String key = selected >= 0 ? "pad_s_" + selected : selected == -1 ? "pad_s_ls" : "pad_s_rs";
        float sc = Math.max(0.5f, Math.min(2f, prefs().getFloat(key, 1f) * f));
        prefs().edit().putFloat(key, sc).apply();
        onSizeChanged(getWidth(), getHeight(), 0, 0); invalidate();
    }
    public void adjustOpacity(float d) {
        opacity = Math.max(0.25f, Math.min(1f, opacity + d));
        prefs().edit().putFloat("pad_opacity", opacity).apply(); invalidate();
    }
    private void savePos(String id, float cx, float cy) {
        if (getWidth() == 0 || getHeight() == 0) return;
        prefs().edit().putFloat("pad_x_" + id, cx / getWidth())
                .putFloat("pad_y_" + id, cy / getHeight()).apply();
    }

    public PadView(Context c) {
        super(c);
        /* Universal touch: always on, no pad option/toggle; hardware pad coexists. */
        opacity = prefs().getFloat("pad_opacity", 0.95f);
        /* v2 default spacing: drop stale saved positions once so the
           no-overlap layout actually shows; editor re-saves after this. */
        if (prefs().getInt("pad_layout_v", 1) < 2) {
            SharedPreferences.Editor ed = prefs().edit();
            for (String k : prefs().getAll().keySet())
                if (k.startsWith("pad_x_") || k.startsWith("pad_y_") || k.startsWith("pad_s_")) ed.remove(k);
            ed.putInt("pad_layout_v", 2).apply();
        }
        stroke.setStyle(Paint.Style.STROKE);
        text.setColor(Color.argb(235, 255, 255, 255));
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Typeface.DEFAULT_BOLD);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        /* LS bottom-left; D-pad directly above the joystick. */
        /* Spacing audited against the device screenshot: no circle, plate
           or label may touch its neighbour at 16:9..21:9. */
        stickR = h * 0.135f; stickCx = w * 0.120f; stickCy = h * 0.790f;
        float dcx = stickCx, dcy = h * 0.465f, db = h * 0.034f, dd = h * 0.072f;
        place(10, dcx, dcy - dd, db); place(11, dcx, dcy + dd, db);
        place(12, dcx - dd, dcy, db); place(13, dcx + dd, dcy, db);
        place(9, w * 0.235f, h * 0.875f, h * 0.036f);          // L3 click

        /* RS camera joystick bottom-right-centre; A/B/X/Y diamond above it,
           sub-labels drawn inside the circles so they cannot overlap. */
        rsR = h * 0.105f; rsCx = w * 0.660f; rsCy = h * 0.800f;
        float fx = w * 0.875f, fy = h * 0.515f, fr = h * 0.052f, fd = h * 0.125f;
        place(0, fx, fy - fd, fr);                              // Y top
        place(1, fx - fd * 0.92f, fy, fr);                      // X left
        place(2, fx + fd * 0.92f, fy, fr);                      // B right
        place(3, fx, fy + fd, fr * 1.08f);                      // A bottom (OK)
        place(8, w * 0.775f, h * 0.875f, h * 0.034f);           // R3 click

        /* Shoulders: LT/LB top-left; RT/RB right edge below the HUD pill,
           clear of the Y button below them. */
        btns[5].r.set(w * 0.018f, h * 0.040f, w * 0.118f, h * 0.140f); // LT
        btns[4].r.set(w * 0.128f, h * 0.040f, w * 0.228f, h * 0.140f); // LB
        btns[7].r.set(w * 0.880f, h * 0.155f, w * 0.980f, h * 0.235f); // RT
        btns[6].r.set(w * 0.880f, h * 0.245f, w * 0.980f, h * 0.325f); // RB

        /* START / SELECT top-centre, always reachable for menus/Tips. */
        btns[14].r.set(w * 0.415f, h * 0.040f, w * 0.490f, h * 0.125f);
        btns[15].r.set(w * 0.500f, h * 0.040f, w * 0.575f, h * 0.125f);
        /* Capture defaults, then apply saved custom layout (Xbox dual-stick default). */
        for (int i = 0; i < btns.length; i++) { defW[i] = btns[i].r.width(); defH[i] = btns[i].r.height(); }
        defStickR = stickR; defRsR = rsR;
        SharedPreferences pf = prefs();
        for (int i = 0; i < btns.length; i++) {
            float sc = pf.getFloat("pad_s_" + i, 1f);
            float cx = pf.getFloat("pad_x_" + i, btns[i].r.centerX() / w) * w;
            float cy = pf.getFloat("pad_y_" + i, btns[i].r.centerY() / h) * h;
            btns[i].r.set(cx - defW[i] * sc / 2, cy - defH[i] * sc / 2,
                          cx + defW[i] * sc / 2, cy + defH[i] * sc / 2);
        }
        stickR = defStickR * pf.getFloat("pad_s_ls", 1f);
        stickCx = pf.getFloat("pad_x_ls", stickCx / w) * w;
        stickCy = pf.getFloat("pad_y_ls", stickCy / h) * h;
        rsR = defRsR * pf.getFloat("pad_s_rs", 1f);
        rsCx = pf.getFloat("pad_x_rs", rsCx / w) * w;
        rsCy = pf.getFloat("pad_y_rs", rsCy / h) * h;
    }

    private void place(int i, float cx, float cy, float r) {
        btns[i].r.set(cx - r, cy - r, cx + r, cy + r);
    }

    @Override protected void onDraw(Canvas cv) {
        setAlpha(opacity);
        float u = Math.min(getWidth(), getHeight()) / 12f;
        /* LS ring + knob. */
        float cx = stickCx, cy = stickCy, r = stickR;
        fill.setShader(new RadialGradient(cx, cy - r * 0.3f, r * 1.15f,
            new int[]{Color.argb(95, 38, 62, 78), Color.argb(80, 10, 20, 30), Color.argb(110, 4, 10, 16)},
            new float[]{0f, 0.65f, 1f}, Shader.TileMode.CLAMP));
        cv.drawCircle(cx, cy, r, fill); fill.setShader(null);
        stroke.setStrokeWidth(Math.max(2f, u * 0.045f));
        stroke.setColor(Color.argb(215, 127, 212, 232)); cv.drawCircle(cx, cy, r, stroke);
        stroke.setColor(Color.argb(110, 127, 212, 232)); cv.drawCircle(cx, cy, r * 0.84f, stroke);
        float kx = cx + lx * r * 0.55f, ky = cy - ly * r * 0.55f, kr = r * 0.42f;
        fill.setShader(new RadialGradient(kx, ky - kr * 0.4f, kr * 1.2f,
            new int[]{Color.argb(215, 92, 112, 128), Color.argb(205, 34, 48, 62), Color.argb(225, 12, 20, 30)},
            new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
        cv.drawCircle(kx, ky, kr, fill); fill.setShader(null);
        stroke.setColor(Color.argb(230, 190, 225, 240)); cv.drawCircle(kx, ky, kr, stroke);
        text.setTextSize(u * 0.34f); text.setColor(Color.argb(240, 235, 245, 250));
        cv.drawText("LS", kx, ky + text.getTextSize() / 3, text);
        /* RS camera ring + knob. */
        float rcx = rsCx, rcy = rsCy, rr = rsR;
        fill.setShader(new RadialGradient(rcx, rcy - rr * 0.3f, rr * 1.15f,
            new int[]{Color.argb(95, 78, 42, 52), Color.argb(80, 30, 14, 22), Color.argb(110, 16, 6, 12)},
            new float[]{0f, 0.65f, 1f}, Shader.TileMode.CLAMP));
        cv.drawCircle(rcx, rcy, rr, fill); fill.setShader(null);
        stroke.setColor(Color.argb(215, 255, 120, 140)); cv.drawCircle(rcx, rcy, rr, stroke);
        stroke.setColor(Color.argb(110, 255, 120, 140)); cv.drawCircle(rcx, rcy, rr * 0.84f, stroke);
        float rkx = rcx + rx * rr * 0.55f, rky = rcy - ry * rr * 0.55f, rkr = rr * 0.42f;
        fill.setShader(new RadialGradient(rkx, rky - rkr * 0.4f, rkr * 1.2f,
            new int[]{Color.argb(215, 128, 92, 104), Color.argb(205, 62, 34, 48), Color.argb(225, 30, 12, 20)},
            new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
        cv.drawCircle(rkx, rky, rkr, fill); fill.setShader(null);
        stroke.setColor(Color.argb(230, 245, 200, 210)); cv.drawCircle(rkx, rky, rkr, stroke);
        text.setTextSize(u * 0.30f);
        cv.drawText("RS", rkx, rky + text.getTextSize() / 3, text);
        for (Btn b : btns) drawBtn(cv, b, u);
        if (editMode) {
            text.setTextSize(u * 0.34f); text.setColor(Color.WHITE);
            cv.drawText("LAYOUT EDITOR - drag buttons / joysticks", getWidth() / 2f, u * 0.75f, text);
            if (selected != -99) {
                RectF sel = selected >= 0 ? btns[selected].r
                        : selected == -1 ? new RectF(stickCx - stickR, stickCy - stickR, stickCx + stickR, stickCy + stickR)
                        : new RectF(rsCx - rsR, rsCy - rsR, rsCx + rsR, rsCy + rsR);
                stroke.setColor(Color.YELLOW); stroke.setStrokeWidth(4f);
                cv.drawRect(sel, stroke);
            }
        }
    }

    private void drawBtn(Canvas cv, Btn btn, float u) {
        boolean down = (held & btn.bits) != 0;
        RectF b = btn.r; float cx = b.centerX(), cy = b.centerY(), r = b.width() / 2f;
        if (!btn.round) { /* plates: shoulders, D-pad, START/SELECT */
            fill.setShader(new RadialGradient(cx, cy - b.height() * 0.4f, b.width() * 0.75f,
                down ? new int[]{Color.argb(215, 110, 150, 175), Color.argb(205, 40, 72, 95)}
                     : new int[]{Color.argb(150, 42, 66, 84), Color.argb(140, 12, 24, 36)},
                null, Shader.TileMode.CLAMP));
            cv.drawRoundRect(b, u * 0.16f, u * 0.16f, fill); fill.setShader(null);
            stroke.setStrokeWidth(Math.max(2f, u * 0.04f));
            stroke.setColor(down ? Color.WHITE : btn.tint);
            cv.drawRoundRect(b, u * 0.16f, u * 0.16f, stroke);
            text.setTextSize(Math.min(b.height() * 0.42f, u * 0.34f));
            text.setColor(Color.argb(248, 240, 248, 252));
            float ty = btn.sub.isEmpty() ? cy + text.getTextSize() / 3 : cy - u * 0.06f;
            cv.drawText(btn.label, cx, ty, text);
            if (!btn.sub.isEmpty()) {
                text.setTextSize(u * 0.20f); text.setColor(Color.argb(220, 220, 235, 245));
                cv.drawText(btn.sub, cx, cy + u * 0.27f, text);
            }
            return;
        }
        /* Round glass face buttons. */
        fill.setShader(new RadialGradient(cx, cy - r * 0.45f, r * 1.25f,
            down ? new int[]{Color.argb(225, 120, 160, 185), Color.argb(215, 45, 80, 105), Color.argb(230, 16, 32, 48)}
                 : new int[]{Color.argb(155, 58, 84, 104), Color.argb(138, 18, 34, 50), Color.argb(168, 6, 14, 24)},
            new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        cv.drawCircle(cx, cy, r, fill); fill.setShader(null);
        stroke.setStrokeWidth(Math.max(2.5f, u * 0.055f));
        stroke.setColor(down ? Color.WHITE : btn.tint);
        if (down) stroke.setShadowLayer(u * 0.18f, 0, 0, btn.tint);
        cv.drawCircle(cx, cy, r - stroke.getStrokeWidth() / 2, stroke);
        stroke.clearShadowLayer();
        fill.setColor(Color.argb(46, 255, 255, 255));
        cv.drawOval(new RectF(cx - r * 0.62f, cy - r * 0.82f, cx + r * 0.62f, cy - r * 0.18f), fill);
        text.setTextSize(r * (btn.label.length() > 1 ? 0.55f : 0.85f));
        text.setColor(Color.argb(252, 242, 248, 252));
        text.setShadowLayer(u * 0.06f, 0, u * 0.03f, Color.BLACK);
        float ly = btn.sub.isEmpty() ? cy + text.getTextSize() / 3
                                     : cy - r * 0.08f;
        cv.drawText(btn.label, cx, ly, text);
        text.clearShadowLayer();
        if (!btn.sub.isEmpty()) {
            /* Inside the circle: a label below the button overlaps the
               next button in the diamond (device screenshot). */
            text.setTextSize(Math.min(u * 0.17f, r * 0.34f));
            text.setColor(Color.argb(235, 232, 242, 248));
            text.setShadowLayer(u * 0.05f, 0, u * 0.02f, Color.BLACK);
            cv.drawText(btn.sub, cx, cy + r * 0.62f, text);
            text.clearShadowLayer();
        }
    }

    private int hit(float x, float y) {
        /* Buttons first so D-pad/shoulders never lose to the stick area. */
        for (int i = 0; i < btns.length; i++) {
            RectF r = new RectF(btns[i].r);
            r.inset(-r.width() * 0.16f, -r.height() * 0.16f);
            if (r.contains(x, y)) return i;
        }
        float dx = x - stickCx, dy = y - stickCy;
        if (dx * dx + dy * dy < stickR * stickR * 1.45f) return -1;
        float rdx = x - rsCx, rdy = y - rsCy;
        if (rdx * rdx + rdy * rdy < rsR * rsR * 1.45f) return -3;
        return -2; /* empty area: right-stick drag / tap click */
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked(), idx = e.getActionIndex(), id = e.getPointerId(idx);
        if (editMode) {
            float x = e.getX(idx), y = e.getY(idx);
            if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_POINTER_DOWN) {
                int h = hit(x, y); selected = (h == -2 ? -99 : h);
            } else if (a == MotionEvent.ACTION_MOVE && selected != -99) {
                if (selected >= 0) {
                    float hw = btns[selected].r.width() / 2, hh = btns[selected].r.height() / 2;
                    btns[selected].r.set(x - hw, y - hh, x + hw, y + hh);
                } else if (selected == -1) { stickCx = x; stickCy = y; }
                else { rsCx = x; rsCy = y; }
            } else if ((a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_POINTER_UP) && selected != -99) {
                if (selected >= 0) savePos("" + selected, btns[selected].r.centerX(), btns[selected].r.centerY());
                else if (selected == -1) savePos("ls", stickCx, stickCy);
                else savePos("rs", rsCx, rsCy);
            }
            invalidate();
            return true;
        }
        switch (a) {
        case MotionEvent.ACTION_DOWN:
        case MotionEvent.ACTION_POINTER_DOWN: {
            int h = hit(e.getX(idx), e.getY(idx));
            owner.put(id, h);
            if (h == -2) {
                dragX0 = dragX = e.getX(idx); dragY0 = dragY = e.getY(idx);
                dragT0 = e.getEventTime(); dragMoved = false;
            }
            if (h >= 0 && (btns[h].bits == A || btns[h].bits == START)) {
                try { Dmc5Activity.nativeKey(VK_RETURN, true); } catch (Throwable ignored) { }
            }
            recompute(); move(e); send();
            return true;
        }
        case MotionEvent.ACTION_MOVE:
            move(e);
            return true;
        case MotionEvent.ACTION_POINTER_UP:
        case MotionEvent.ACTION_UP:
        case MotionEvent.ACTION_CANCEL: {
            Integer h = owner.get(id);
            if (a == MotionEvent.ACTION_CANCEL) owner.clear(); else owner.remove(id);
            if (h != null && h == -2 && a != MotionEvent.ACTION_CANCEL
                    && !dragMoved && e.getEventTime() - dragT0 < 600) {
                Dmc5Activity.nativeTap(e.getX(idx) / getWidth(), e.getY(idx) / getHeight());
            }
            if (h != null && h >= 0 && (btns[h].bits == A || btns[h].bits == START)) {
                try { Dmc5Activity.nativeKey(VK_RETURN, false); } catch (Throwable ignored) { }
            }
            if (owner.size() == 0) { lx = ly = rx = ry = 0; }
            recompute(); send();
            return true;
        }
        }
        return true;
    }

    private void recompute() {
        held = 0;
        boolean stick = false, drag = false;
        for (int i = 0; i < owner.size(); i++) {
            int h = owner.valueAt(i);
            if (h >= 0) held |= btns[h].bits;
            if (h == -1) stick = true;
            if (h == -2 || h == -3) drag = true;
        }
        if (!stick) { lx = 0; ly = 0; }
        if (!drag) { rx = 0; ry = 0; }
    }

    private void move(MotionEvent e) {
        boolean changed = false;
        for (int i = 0; i < e.getPointerCount(); i++) {
            Integer h = owner.get(e.getPointerId(i));
            if (h == null) continue;
            float x = e.getX(i), y = e.getY(i);
            if (h == -1) {
                float dx = (x - stickCx) / stickR, dy = (y - stickCy) / stickR;
                float m = (float) Math.hypot(dx, dy);
                if (m > 1) { dx /= m; dy /= m; }
                if (dx != lx || -dy != ly) { lx = dx; ly = -dy; changed = true; }
            } else if (h == -3) {
                float dx = (x - rsCx) / rsR, dy = (y - rsCy) / rsR;
                float m = (float) Math.hypot(dx, dy);
                if (m > 1) { dx /= m; dy /= m; }
                if (dx != rx || -dy != ry) { rx = dx; ry = -dy; changed = true; }
            } else if (h == -2) {
                float dx = x - dragX0, dy = y - dragY0;
                if (Math.hypot(dx, dy) > Math.max(stickR * 0.35f, 28f)) dragMoved = true;
                if (dragMoved) {
                    /* Drag distance = right-stick deflection (camera). */
                    float scale = Math.max(stickR * 1.6f, 1f);
                    float nx = Math.max(-1f, Math.min(1f, dx / scale));
                    float ny = Math.max(-1f, Math.min(1f, -dy / scale));
                    if (nx != rx || ny != ry) { rx = nx; ry = ny; changed = true; }
                }
                dragX = x; dragY = y;
            }
        }
        if (changed) send();
    }

    private void send() {
        Dmc5Activity.nativeSetPad(held & 0xFFFF, (held & LT) != 0 ? 255 : 0,
                (held & RT) != 0 ? 255 : 0,
                (int) (lx * 32767), (int) (ly * 32767),
                (int) (rx * 32767), (int) (ry * 32767));
        invalidate();
    }
}
