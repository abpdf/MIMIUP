package com.mimiup.studio;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.SparseIntArray;
import android.view.MotionEvent;
import android.view.View;

final class PianoView extends View {
    interface Keys {
        void down(int pointer, int pitch);
        void up(int pointer);
    }

    private final Keys keys;
    private final StudioColors colors;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final SparseIntArray pointers = new SparseIntArray();
    private final float density;
    private final int[] whiteKeys = new int[15];
    private final String[] octaveNames = new String[15];
    private int octave = -1;
    private int count;

    PianoView(Context context, StudioColors colors, Keys keys) {
        super(context);
        this.colors = colors;
        this.keys = keys;
        density = getResources().getDisplayMetrics().density;
        setOctave(4);
        setContentDescription("虚拟钢琴。支持同时按下多枚琴键");
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    static boolean isBlack(int pitch) {
        int degree = pitch % 12;
        return degree == 1 || degree == 3 || degree == 6 || degree == 8 || degree == 10;
    }

    void setOctave(int octave) {
        if (this.octave != octave) {
            releaseAll();
            this.octave = octave;
            count = 0;
            int base = 12 * (octave + 1);
            for (int pitch = Math.max(21, base); pitch <= Math.min(108, base + 24); pitch++) {
                if (!isBlack(pitch)) {
                    whiteKeys[count] = pitch;
                    octaveNames[count] = count == 0 || pitch % 12 == 0
                            ? MusicProject.pitchName(pitch) : null;
                    count++;
                }
            }
            invalidate();
        }
    }

    void releaseAll() {
        if (pointers.size() > 0) {
            for (int index = 0; index < pointers.size(); index++) {
                keys.up(pointers.keyAt(index));
            }
            pointers.clear();
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float unit = getWidth() / (float) count;
        float bottom = getHeight();
        canvas.drawColor(colors.rail);
        for (int index = 0; index < count; index++) {
            int pitch = whiteKeys[index];
            boolean held = held(pitch);
            float left = unit * index;
            paint.setColor(held ? colors.accent : colors.white);
            canvas.drawRoundRect(left + .7f * density, 0, left + unit - .4f * density,
                    bottom - 1.5f * density, 2 * density, 2 * density, paint);
            paint.setColor(held ? colors.ink : colors.border);
            canvas.drawRect(left, 0, left + density, bottom, paint);
            if (octaveNames[index] != null) {
                paint.setColor(held ? colors.white : colors.accent);
                paint.setTypeface(Typeface.DEFAULT_BOLD);
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setTextSize(10 * density);
                canvas.drawText(octaveNames[index], left + unit / 2, bottom - 8 * density, paint);
            }
        }
        for (int index = 1; index < count; index++) {
            int pitch = whiteKeys[index] - 1;
            if (isBlack(pitch)) {
                float left = (index - .31f) * unit;
                float right = (index + .31f) * unit;
                paint.setColor(held(pitch) ? colors.accent : colors.ink);
                canvas.drawRoundRect(left, 0, right, bottom * .59f,
                        2.5f * density, 2.5f * density, paint);
                if (held(pitch)) {
                    paint.setColor(colors.white);
                    canvas.drawRect(left + 3 * density, bottom * .48f, right - 3 * density,
                            bottom * .51f, paint);
                }
            }
        }
        paint.setColor(colors.strongBorder);
        canvas.drawRect(0, 0, getWidth(), density, paint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int index = event.getActionIndex();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                // The same key handling applies when another finger is already down.
            case MotionEvent.ACTION_POINTER_DOWN:
                updatePointer(event.getPointerId(index), event.getX(index), event.getY(index));
                return true;
            case MotionEvent.ACTION_MOVE:
                for (int pointer = 0; pointer < event.getPointerCount(); pointer++) {
                    updatePointer(event.getPointerId(pointer), event.getX(pointer), event.getY(pointer));
                }
                return true;
            case MotionEvent.ACTION_UP:
                performClick();
                // Release the last pointer through the same path as other pointers.
            case MotionEvent.ACTION_POINTER_UP:
                release(event.getPointerId(index));
                return true;
            case MotionEvent.ACTION_CANCEL:
                releaseAll();
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private void updatePointer(int pointer, float x, float y) {
        int pitch = pitchAt(x, y);
        if (pitch == pointers.get(pointer, -1)) {
            return;
        }
        release(pointer);
        if (pitch >= 0) {
            pointers.put(pointer, pitch);
            keys.down(pointer, pitch);
            invalidate();
        }
    }

    private void release(int pointer) {
        if (pointers.indexOfKey(pointer) >= 0) {
            keys.up(pointer);
            pointers.delete(pointer);
            invalidate();
        }
    }

    private int pitchAt(float x, float y) {
        if (x < 0 || x >= getWidth() || y < 0 || y >= getHeight()) {
            return -1;
        }
        float key = x * count / getWidth();
        if (y < getHeight() * .59f) {
            int boundary = Math.round(key);
            if (boundary > 0 && boundary < count && Math.abs(key - boundary) <= .31f) {
                int black = whiteKeys[boundary] - 1;
                if (isBlack(black)) {
                    return black;
                }
            }
        }
        return whiteKeys[(int) key];
    }

    private boolean held(int pitch) {
        return pointers.indexOfValue(pitch) >= 0;
    }
}
