package dev.rinto02.dmc5;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.SparseArray;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

/**
 * Resident Evil 2 touch gamepad overlay driving XInput pad 0 + right-side drag look (Dmc5Activity.native*).
 * Includes D-Pad quick-weapon shortcuts (Up/Down/Left/Right), Aim (LT), Fire (RT), Reload (X),
 * Inventory (Y), Interact (A), Cancel/Quick-Turn (B), Run (LB), Sub-Weapon (RB), Map (Back), Pause (Start).
 */
public class PadView extends View {
    static final int DPAD_UP = 0x1, DPAD_DOWN = 0x2, DPAD_LEFT = 0x4, DPAD_RIGHT = 0x8;
    static final int START = 0x10, BACK = 0x20, LS = 0x40, RS = 0x80, LB = 0x100, RB = 0x200;
    static final int A = 0x1000, B = 0x2000, X = 0x4000, Y = 0x8000;
    static final int LT = 1 << 16, RT = 1 << 17;

    private static final class Btn {
        final String label; final String sub; final int bits; final RectF r = new RectF(); final boolean round;
        final int tint; String badge="";
        Btn(String label, String sub, int bits, boolean round, int tint) {
            this.label = label; this.sub = sub; this.bits = bits; this.round = round; this.tint = tint;
        }
    }

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG),
            text = new Paint(Paint.ANTI_ALIAS_FLAG);
    /* DMC5 layout (user design): Y melee, X shoot, B special/style, A jump,
       RB dodge/lock-on, LB Devil Trigger, RS special, Taunt = Back/View. */
    private final Btn[] btns = {
        new Btn("\u2694", "MELEE ATTACK", Y, true, 0xFFD8A84E),
        new Btn("\u2316", "SHOOT / RANGED", X, true, 0xFF7FD4E8),
        new Btn("\u2726", "SPECIAL / STYLE", B, true, 0xFFE86A6A),
        new Btn("\u2B06", "JUMP", A, true, 0xFF7FE8A8),
        new Btn("RB", "DODGE /\nLOCK-ON", RB, true, 0xFFB8C4D4),
        new Btn("\u2620", "DEVIL TRIGGER", LB, true, 0xFF7FA8E8),
        new Btn("\u2727", "DOPPELGANGER /\nSPECIAL", RS, true, 0xFFB8C4D4),
        new Btn("\u263A", "TAUNT", BACK, true, 0xFFB8C4D4),
        new Btn("WEAPON \u25C0  LT", "", LT, false, 0xFF7FD4E8),
        new Btn("RT  WEAPON \u25B6", "", RT, false, 0xFF7FD4E8),
        new Btn("\u25B2", "D-PAD", DPAD_UP, false, 0xFFB8C4D4),
        new Btn("\u25BC", "", DPAD_DOWN, false, 0xFFB8C4D4),
        new Btn("\u25C0", "", DPAD_LEFT, false, 0xFFB8C4D4),
        new Btn("\u25B6", "", DPAD_RIGHT, false, 0xFFB8C4D4),
        new Btn("LS", "", LS, true, 0xFF7FD4E8),
        new Btn("START", "", START, false, 0xFFB8C4D4),
    };
    { btns[0].badge="Y"; btns[1].badge="X"; btns[2].badge="B"; btns[3].badge="A";
      btns[4].badge="RB"; btns[5].badge="LB"; btns[6].badge="RS"; }
    private float lookX, lookY;
    static final float LOOK_GAIN = 1.0f;
    private final SparseArray<Integer> owner = new SparseArray<>();
    private float stickCx, stickCy, stickR, rStickCx, rStickCy, rStickR, lx, ly, rx, ry, rsX0, rsY0;
    private long rsT0;
    private boolean rsMoved;
    private int held;

    private static boolean hasHardwareGamepad() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null) continue;
            int src = d.getSources();
            if ((src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                    || (src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) {
                return true;
            }
        }
        return false;
    }

    public PadView(Context c) {
        super(c);
        /* Universal touch: always on unless explicitly off; hardware pad coexists. */
        /* universal touch always on, no pad option/toggle */
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(3f);
        stroke.setColor(Color.argb(170, 255, 255, 255));
        text.setColor(Color.argb(225, 255, 255, 255));
        text.setTextAlign(Paint.Align.CENTER);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        float u = Math.min(w, h) / 12f;
        /* Left stick: big ring bottom-left, as in the design. */
        stickR = h * 0.118f; stickCx = w * 0.095f; stickCy = h * 0.80f;
        rStickR = stickR; rStickCx = -9999; rStickCy = -9999; /* camera = drag look, no RS stick drawn */
        /* Right cluster, positions from the design (fractions of w/h). */
        place(0, w * 0.838f, h * 0.535f, h * 0.068f);  // Y melee
        place(1, w * 0.772f, h * 0.632f, h * 0.058f);  // X shoot
        place(2, w * 0.918f, h * 0.628f, h * 0.058f);  // B special
        place(3, w * 0.838f, h * 0.832f, h * 0.058f);  // A jump
        place(4, w * 0.838f, h * 0.690f, h * 0.043f);  // RB dodge
        place(5, w * 0.918f, h * 0.832f, h * 0.068f);  // LB Devil Trigger
        place(6, w * 0.918f, h * 0.455f, h * 0.045f);  // RS special
        place(7, w * 0.755f, h * 0.832f, h * 0.043f);  // Taunt
        btns[8].r.set(w * 0.035f, h * 0.445f, w * 0.145f, h * 0.50f);   // LT weapon
        btns[9].r.set(w * 0.155f, h * 0.445f, w * 0.265f, h * 0.50f);   // RT weapon
        float dcx = w * 0.245f, dcy = h * 0.625f, db = h * 0.032f, dd = h * 0.072f;
        place(10, dcx, dcy - dd, db); place(11, dcx, dcy + dd, db);
        place(12, dcx - dd, dcy, db); place(13, dcx + dd, dcy, db);
        place(14, stickCx + stickR * 1.15f, stickCy + stickR * 0.95f, h * 0.035f); // LS click
        btns[15].r.set(w * 0.465f, h * 0.025f, w * 0.535f, h * 0.085f); // START top-center, HUD top-right
        text.setTextSize(u * 0.42f);
    }

    private void place(int i, float cx, float cy, float r) { btns[i].r.set(cx - r, cy - r, cx + r, cy + r); }

    @Override protected void onDraw(Canvas cv) {
        float u = Math.min(getWidth(), getHeight()) / 12f;
        text.setTypeface(Typeface.DEFAULT_BOLD);
        /* LS ring: dark glass disc, cyan double ring, tick marks, glass knob. */
        float cx = stickCx, cy = stickCy, r = stickR;
        fill.setShader(new RadialGradient(cx, cy - r * 0.3f, r * 1.15f,
            new int[]{Color.argb(105, 38, 62, 78), Color.argb(88, 10, 20, 30), Color.argb(120, 4, 10, 16)},
            new float[]{0f, 0.65f, 1f}, Shader.TileMode.CLAMP));
        cv.drawCircle(cx, cy, r, fill); fill.setShader(null);
        stroke.setStrokeWidth(Math.max(2f, u * 0.045f));
        stroke.setColor(Color.argb(215, 127, 212, 232)); cv.drawCircle(cx, cy, r, stroke);
        stroke.setColor(Color.argb(120, 127, 212, 232)); cv.drawCircle(cx, cy, r * 0.84f, stroke);
        for (int i = 0; i < 12; i++) {
            double an = i * Math.PI / 6;
            cv.drawLine(cx + (float) Math.cos(an) * r * 0.88f, cy + (float) Math.sin(an) * r * 0.88f,
                        cx + (float) Math.cos(an) * r * 0.98f, cy + (float) Math.sin(an) * r * 0.98f, stroke);
        }
        float kx = cx + lx * r * 0.55f, ky = cy - ly * r * 0.55f, kr = r * 0.40f;
        fill.setShader(new RadialGradient(kx, ky - kr * 0.4f, kr * 1.2f,
            new int[]{Color.argb(215, 92, 112, 128), Color.argb(205, 34, 48, 62), Color.argb(225, 12, 20, 30)},
            new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
        cv.drawCircle(kx, ky, kr, fill); fill.setShader(null);
        stroke.setColor(Color.argb(230, 190, 225, 240)); cv.drawCircle(kx, ky, kr, stroke);
        text.setTextSize(u * 0.34f); text.setColor(Color.argb(240, 235, 245, 250));
        cv.drawText("LS", kx, ky + text.getTextSize() / 3, text);
        for (int i = 0; i < btns.length; i++) drawBtn(cv, btns[i], i, u);
    }

    private void drawBtn(Canvas cv, Btn btn, int idx, float u) {
        boolean down = (held & btn.bits) != 0;
        RectF b = btn.r; float cx = b.centerX(), cy = b.centerY(), r = b.width() / 2f;
        if (idx == 8 || idx == 9) { /* LT/RT angled weapon plates */
            Path path = new Path(); float cut = b.height() * 0.45f;
            if (idx == 8) { path.moveTo(b.left + cut, b.top); path.lineTo(b.right, b.top); path.lineTo(b.right, b.bottom); path.lineTo(b.left, b.bottom); }
            else { path.moveTo(b.left, b.top); path.lineTo(b.right - cut, b.top); path.lineTo(b.right, b.bottom); path.lineTo(b.left, b.bottom); }
            path.close();
            fill.setColor(down ? Color.argb(200, 70, 130, 155) : Color.argb(150, 16, 34, 48));
            cv.drawPath(path, fill);
            stroke.setStrokeWidth(Math.max(2f, u * 0.04f));
            stroke.setColor(Color.argb(225, 140, 215, 235)); cv.drawPath(path, stroke);
            text.setTextSize(u * 0.30f); text.setColor(Color.argb(245, 235, 248, 252));
            cv.drawText(btn.label, cx, cy + text.getTextSize() / 3, text);
            return;
        }
        if (idx >= 10 && idx <= 13) { /* D-pad glass squares */
            fill.setShader(new RadialGradient(cx, cy - r * 0.4f, r * 1.3f,
                new int[]{Color.argb(170, 52, 76, 94), Color.argb(150, 14, 26, 38)},
                null, Shader.TileMode.CLAMP));
            cv.drawRoundRect(b, r * 0.28f, r * 0.28f, fill); fill.setShader(null);
            stroke.setStrokeWidth(Math.max(2f, u * 0.04f));
            stroke.setColor(down ? Color.WHITE : Color.argb(220, 160, 205, 225));
            cv.drawRoundRect(b, r * 0.28f, r * 0.28f, stroke);
            text.setTextSize(r * 0.85f); text.setColor(Color.argb(245, 240, 248, 252));
            cv.drawText(btn.label, cx, cy + text.getTextSize() / 3, text);
            if (idx == 10) { text.setTextSize(u * 0.24f);
                cv.drawText("D-PAD", cx, b.bottom + u * 0.85f + r * 2.1f, text); }
            return;
        }
        if (idx == 15) { /* START small plate top-right */
            fill.setColor(down ? Color.argb(200, 70, 130, 155) : Color.argb(140, 16, 34, 48));
            cv.drawRoundRect(b, u * 0.18f, u * 0.18f, fill);
            stroke.setColor(Color.argb(220, 160, 205, 225)); cv.drawRoundRect(b, u * 0.18f, u * 0.18f, stroke);
            text.setTextSize(u * 0.30f); text.setColor(Color.argb(245, 240, 248, 252));
            cv.drawText(btn.label, cx, cy + text.getTextSize() / 3, text);
            return;
        }
        /* Circular glass button: radial glass, tinted rim, inner ring, glow when pressed. */
        int tint = btn.tint;
        fill.setShader(new RadialGradient(cx, cy - r * 0.45f, r * 1.25f,
            down ? new int[]{Color.argb(225, 120, 160, 185), Color.argb(215, 45, 80, 105), Color.argb(230, 16, 32, 48)}
                 : new int[]{Color.argb(165, 58, 84, 104), Color.argb(145, 18, 34, 50), Color.argb(175, 6, 14, 24)},
            new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        cv.drawCircle(cx, cy, r, fill); fill.setShader(null);
        stroke.setStrokeWidth(Math.max(2.5f, u * 0.055f));
        stroke.setColor(down ? Color.WHITE : tint);
        if (down) stroke.setShadowLayer(u * 0.18f, 0, 0, tint);
        cv.drawCircle(cx, cy, r - stroke.getStrokeWidth() / 2, stroke);
        stroke.clearShadowLayer();
        stroke.setStrokeWidth(Math.max(1.5f, u * 0.03f));
        stroke.setColor(Color.argb(130, 210, 235, 248)); cv.drawCircle(cx, cy, r * 0.82f, stroke);
        /* gloss highlight */
        fill.setColor(Color.argb(52, 255, 255, 255));
        cv.drawOval(new RectF(cx - r * 0.62f, cy - r * 0.82f, cx + r * 0.62f, cy - r * 0.18f), fill);
        /* weapon icon glyph */
        text.setTextSize(r * (idx == 4 || idx == 14 ? 0.52f : 0.78f));
        text.setColor(Color.argb(250, 242, 248, 252));
        text.setShadowLayer(u * 0.06f, 0, u * 0.03f, Color.BLACK);
        cv.drawText(btn.label, cx, cy + text.getTextSize() / 3, text);
        text.clearShadowLayer();
        /* label above for Y/RS, below for the rest, as in the design */
        if (!btn.sub.isEmpty()) {
            text.setTextSize(u * 0.24f); text.setColor(Color.argb(238, 232, 242, 248));
            text.setShadowLayer(u * 0.05f, 0, u * 0.02f, Color.BLACK);
            String[] lines = btn.sub.split("\n");
            boolean above = (idx == 0 || idx == 6);
            for (int i = 0; i < lines.length; i++) {
                float y = above ? b.top - u * 0.18f - (lines.length - 1 - i) * u * 0.30f
                                : b.bottom + u * 0.36f + i * u * 0.30f;
                float lx2 = Math.max(text.measureText(lines[i]) / 2 + 4, Math.min(getWidth() - text.measureText(lines[i]) / 2 - 4, cx)); cv.drawText(lines[i], lx2, y, text);
            }
            text.clearShadowLayer();
        }
        /* letter badge at bottom edge */
        if (!btn.badge.isEmpty()) {
            float br = u * 0.21f, bx = cx, by = b.bottom - br * 0.35f;
            fill.setColor(Color.argb(235, 10, 18, 28)); cv.drawCircle(bx, by, br, fill);
            stroke.setStrokeWidth(Math.max(1.5f, u * 0.03f)); stroke.setColor(tint);
            cv.drawCircle(bx, by, br, stroke);
            text.setTextSize(br * (btn.badge.length() > 1 ? 0.72f : 0.95f));
            text.setColor(Color.argb(250, 240, 248, 252));
            cv.drawText(btn.badge, bx, by + text.getTextSize() / 3, text);
        }
    }

    private int hit(float x, float y) {
        float dx = x - stickCx, dy = y - stickCy;
        if (dx * dx + dy * dy < stickR * stickR * 2.1f) return -1;
        float rdx = x - rStickCx, rdy = y - rStickCy;
        if (rdx * rdx + rdy * rdy < rStickR * rStickR * 1.9f) return -4;
        for (int i = 0; i < btns.length; i++) {
            RectF r = new RectF(btns[i].r);
            r.inset(-r.width() * 0.14f, -r.height() * 0.14f);
            if (r.contains(x, y)) return i;
        }
        return -2;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked(), idx = e.getActionIndex(), id = e.getPointerId(idx);
        switch (a) {
        case MotionEvent.ACTION_DOWN: case MotionEvent.ACTION_POINTER_DOWN: {
            int h = hit(e.getX(idx), e.getY(idx));
            owner.put(id, h);
            if (h == -2) { rsX0 = lookX = e.getX(idx); rsY0 = lookY = e.getY(idx); rsT0 = e.getEventTime(); rsMoved = false; }
            if (h >= 0) { held |= btns[h].bits; send(); }
            move(e);
            return true;
        }
        case MotionEvent.ACTION_MOVE:
            move(e);
            return true;
        case MotionEvent.ACTION_UP: case MotionEvent.ACTION_POINTER_UP: case MotionEvent.ACTION_CANCEL: {
            Integer h = owner.get(id);
            owner.remove(id);
            if (a == MotionEvent.ACTION_CANCEL || a == MotionEvent.ACTION_UP) owner.clear();
            if (h != null) {
                if (h == -1) { lx = 0; ly = 0; }
                if (h == -4) { rx = 0; ry = 0; }
                if (h == -2) {
                    if (!rsMoved && e.getEventTime() - rsT0 < 300)
                        Dmc5Activity.nativeTap(e.getX(idx) / getWidth(), e.getY(idx) / getHeight());
                }
                if (h >= 0) held &= ~btns[h].bits;
            }
            if (owner.size() == 0) { held = 0; lx = ly = rx = ry = 0; }
            send();
            return true;
        }
        }
        return true;
    }

    private void move(MotionEvent e) {
        boolean padChanged = false;
        for (int i = 0; i < e.getPointerCount(); i++) {
            Integer h = owner.get(e.getPointerId(i));
            if (h == null) continue;
            float x = e.getX(i), y = e.getY(i);
            if (h == -1) {
                float dx = (x - stickCx) / stickR, dy = (y - stickCy) / stickR, m = (float) Math.hypot(dx, dy);
                if (m > 1) { dx /= m; dy /= m; }
                if (dx != lx || -dy != ly) { lx = dx; ly = -dy; padChanged = true; }
            } else if (h == -4) {
                float dx = (x - rStickCx) / rStickR, dy = (y - rStickCy) / rStickR, m = (float) Math.hypot(dx, dy);
                if (m > 1) { dx /= m; dy /= m; }
                if (dx != rx || -dy != ry) { rx = dx; ry = -dy; padChanged = true; }
            } else if (h == -2) {
                if (Math.hypot(x - rsX0, y - rsY0) > Math.max(stickR * 0.15f, 12f)) rsMoved = true;
                if (rsMoved) Dmc5Activity.nativeLook((x - lookX) * LOOK_GAIN / getWidth(), (y - lookY) * LOOK_GAIN / getHeight());
                lookX = x; lookY = y;
            }
        }
        if (padChanged) send();
    }

    private void release() { owner.clear(); held = 0; lx = ly = rx = ry = 0; send(); }

    private void send() {
        Dmc5Activity.nativeSetPad(held & 0xFFFF, (held & LT) != 0 ? 255 : 0, (held & RT) != 0 ? 255 : 0,
                (int) (lx * 32767), (int) (ly * 32767), (int) (rx * 32767), (int) (ry * 32767));
        invalidate();
    }
}
