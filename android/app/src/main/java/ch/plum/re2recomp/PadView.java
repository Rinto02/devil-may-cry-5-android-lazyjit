package ch.plum.re2recomp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.SparseArray;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

/**
 * Resident Evil 2 touch gamepad overlay driving XInput pad 0 + right-side drag look (Re2Activity.native*).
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
        final int tint;
        Btn(String label, String sub, int bits, boolean round, int tint) {
            this.label = label; this.sub = sub; this.bits = bits; this.round = round; this.tint = tint;
        }
    }

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG),
            text = new Paint(Paint.ANTI_ALIAS_FLAG);
    /* DMC5 layout (user design): Y melee, X shoot, B special/style, A jump,
       RB dodge/lock-on, LB Devil Trigger, RS special, Taunt = Back/View. */
    private final Btn[] btns = {
        new Btn("\u2694", "MELEE ATTACK\nY", Y, true, 0xFFD8A84E),
        new Btn("\u2316", "SHOOT / RANGED\nX", X, true, 0xFF7FD4E8),
        new Btn("\u2726", "SPECIAL / STYLE\nB", B, true, 0xFFE86A6A),
        new Btn("\u2B06", "JUMP\nA", A, true, 0xFF7FE8A8),
        new Btn("RB", "DODGE /\nLOCK-ON", RB, true, 0xFFB8C4D4),
        new Btn("\u2620", "DEVIL TRIGGER\nLB", LB, true, 0xFF7FA8E8),
        new Btn("\u2727", "DOPPELGANGER /\nSPECIAL  RS", RS, true, 0xFFB8C4D4),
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
    private final RectF toggle = new RectF();
    private boolean shown;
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

    public void hideForGamepad() {
        if (shown) {
            shown = false;
            release();
            invalidate();
        }
    }

    public PadView(Context c, String touchMode) {
        super(c);
        /* Universal touch: always on unless explicitly off; hardware pad coexists. */
        shown = !"off".equals(touchMode);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(3f);
        stroke.setColor(Color.argb(170, 255, 255, 255));
        text.setColor(Color.argb(225, 255, 255, 255));
        text.setTextAlign(Paint.Align.CENTER);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        float u = Math.min(w, h) / 12f;
        /* Left stick: big ring bottom-left, as in the design. */
        stickR = h * 0.145f; stickCx = w * 0.105f; stickCy = h * 0.79f;
        rStickR = stickR; rStickCx = -9999; rStickCy = -9999; /* camera = drag look, no RS stick drawn */
        /* Right cluster, positions from the design (fractions of w/h). */
        place(0, w * 0.835f, h * 0.545f, h * 0.085f);  // Y melee
        place(1, w * 0.765f, h * 0.645f, h * 0.072f);  // X shoot
        place(2, w * 0.925f, h * 0.635f, h * 0.072f);  // B special
        place(3, w * 0.835f, h * 0.845f, h * 0.072f);  // A jump
        place(4, w * 0.835f, h * 0.695f, h * 0.052f);  // RB dodge
        place(5, w * 0.925f, h * 0.845f, h * 0.085f);  // LB Devil Trigger
        place(6, w * 0.925f, h * 0.465f, h * 0.055f);  // RS special
        place(7, w * 0.745f, h * 0.845f, h * 0.052f);  // Taunt
        btns[8].r.set(w * 0.035f, h * 0.445f, w * 0.145f, h * 0.50f);   // LT weapon
        btns[9].r.set(w * 0.155f, h * 0.445f, w * 0.265f, h * 0.50f);   // RT weapon
        float dcx = w * 0.245f, dcy = h * 0.625f, db = h * 0.032f, dd = h * 0.072f;
        place(10, dcx, dcy - dd, db); place(11, dcx, dcy + dd, db);
        place(12, dcx - dd, dcy, db); place(13, dcx + dd, dcy, db);
        place(14, stickCx + stickR * 1.15f, stickCy + stickR * 0.95f, h * 0.035f); // LS click
        btns[15].r.set(w - u * 3.4f, u * 1.35f, w - u * 1.35f, u * 2.0f);          // START under gear
        toggle.set(w - u * 1.15f, u * 0.35f, w - u * 0.35f, u * 1.15f);            // gear
        text.setTextSize(u * 0.42f);
    }

    private void place(int i, float cx, float cy, float r) { btns[i].r.set(cx - r, cy - r, cx + r, cy + r); }

    @Override protected void onDraw(Canvas cv) {
        float u = Math.min(getWidth(), getHeight()) / 12f;
        /* Settings gear, top-right (toggles the touch layout). */
        fill.setColor(Color.argb(140, 10, 14, 20));
        cv.drawRoundRect(toggle, u * 0.18f, u * 0.18f, fill);
        cv.drawRoundRect(toggle, u * 0.18f, u * 0.18f, stroke);
        float gs = text.getTextSize(); text.setTextSize(u * 0.55f);
        cv.drawText("\u2699", toggle.centerX(), toggle.centerY() + text.getTextSize() / 3, text);
        text.setTextSize(gs);
        if (!shown) return;
        /* Left analog ring with tick marks + LS knob. */
        fill.setColor(Color.argb(45, 20, 40, 55));
        cv.drawCircle(stickCx, stickCy, stickR, fill);
        stroke.setColor(Color.argb(200, 127, 212, 232));
        cv.drawCircle(stickCx, stickCy, stickR, stroke);
        cv.drawCircle(stickCx, stickCy, stickR * 0.82f, stroke);
        for (int i = 0; i < 8; i++) {
            double an = i * Math.PI / 4;
            cv.drawLine(stickCx + (float) Math.cos(an) * stickR * 0.9f, stickCy + (float) Math.sin(an) * stickR * 0.9f,
                        stickCx + (float) Math.cos(an) * stickR, stickCy + (float) Math.sin(an) * stickR, stroke);
        }
        fill.setColor(Color.argb(170, 30, 45, 60));
        cv.drawCircle(stickCx + lx * stickR * 0.55f, stickCy - ly * stickR * 0.55f, stickR * 0.38f, fill);
        cv.drawCircle(stickCx + lx * stickR * 0.55f, stickCy - ly * stickR * 0.55f, stickR * 0.38f, stroke);
        cv.drawText("LS", stickCx + lx * stickR * 0.55f,
                    stickCy - ly * stickR * 0.55f + text.getTextSize() / 3, text);
        stroke.setColor(Color.argb(170, 255, 255, 255));
        for (Btn btn : btns) {
            boolean down = (held & btn.bits) != 0;
            fill.setColor(down ? Color.argb(190, 218, 56, 58) : Color.argb(120, 12, 20, 30));
            stroke.setColor(down ? Color.WHITE : btn.tint);
            if (btn.round) { cv.drawOval(btn.r, fill); cv.drawOval(btn.r, stroke); }
            else { cv.drawRoundRect(btn.r, u * 0.16f, u * 0.16f, fill); cv.drawRoundRect(btn.r, u * 0.16f, u * 0.16f, stroke); }
            float ts = text.getTextSize();
            text.setTextSize(btn.round ? btn.r.height() * 0.34f : u * 0.34f);
            cv.drawText(btn.label, btn.r.centerX(), btn.r.centerY() + text.getTextSize() / 3, text);
            text.setTextSize(ts);
            if (!btn.sub.isEmpty()) {
                float ss = text.getTextSize(); text.setTextSize(u * 0.26f);
                String[] lines = btn.sub.split("\n");
                for (int i = 0; i < lines.length; i++)
                    cv.drawText(lines[i], btn.r.centerX(), btn.r.bottom + u * 0.34f + i * u * 0.3f, text);
                text.setTextSize(ss);
            }
        }
        stroke.setColor(Color.argb(170, 255, 255, 255));
    }

    private int hit(float x, float y) {
        if (toggle.contains(x, y)) return -3;
        if (!shown) return -2;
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
            if (h == -3) { shown = !shown; release(); invalidate(); return true; }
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
                        Re2Activity.nativeTap(e.getX(idx) / getWidth(), e.getY(idx) / getHeight());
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
                if (rsMoved) Re2Activity.nativeLook((x - lookX) * LOOK_GAIN / getWidth(), (y - lookY) * LOOK_GAIN / getHeight());
                lookX = x; lookY = y;
            }
        }
        if (padChanged) send();
    }

    private void release() { owner.clear(); held = 0; lx = ly = rx = ry = 0; send(); }

    private void send() {
        Re2Activity.nativeSetPad(held & 0xFFFF, (held & LT) != 0 ? 255 : 0, (held & RT) != 0 ? 255 : 0,
                (int) (lx * 32767), (int) (ly * 32767), (int) (rx * 32767), (int) (ry * 32767));
        invalidate();
    }
}
