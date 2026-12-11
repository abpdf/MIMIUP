package com.mimiup.studio;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

import java.util.Collections;
import java.util.List;

final class RollView extends View {
    private static final int ROWS = 13;
    private static final String[] PITCH_NAMES = new String[109];
    private static final String[] BAR_NAMES = new String[MusicProject.MAX_BARS];
    private static final String[] BEAT_NAMES = {"1", "2", "3", "4"};

    static {
        for (int pitch = 21; pitch < PITCH_NAMES.length; pitch++) {
            PITCH_NAMES[pitch] = MusicProject.pitchName(pitch);
        }
        for (int bar = 0; bar < BAR_NAMES.length; bar++) {
            BAR_NAMES[bar] = bar < 9 ? "0" + (bar + 1) : Integer.toString(bar + 1);
        }
    }

    interface Editor {
        void chord(int bar);
        void seek(int tick);
        void empty(int tick, int pitch);
        void tap(MusicProject.Note note);
        void move(MusicProject.Note note, int tick, int pitch, int length);
    }

    private final Editor editor;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path marker = new Path();
    private final float density;
    private final float labelWidth;
    private final float chordBottom;
    private final float gridTop;
    private final StudioColors colors;
    private MusicProject project;
    private MusicProject.Note selected;
    private List<MusicProject.Note> generated = Collections.emptyList();
    private int track;
    private int page;
    private int lowPitch;
    private int step;
    private boolean eraser;
    private int cursor;
    private boolean running;

    private float downX;
    private float downY;
    private MusicProject.Note touched;
    private boolean stretching;
    private boolean dragging;
    private int dragTick;
    private int dragPitch;
    private int dragLength;

    RollView(Context context, StudioColors colors, Editor editor) {
        super(context);
        this.colors = colors;
        this.editor = editor;
        density = getResources().getDisplayMetrics().density;
        labelWidth = 42 * density;
        chordBottom = 33 * density;
        gridTop = chordBottom + 18 * density;
        setContentDescription("钢琴卷帘。顶部选择和弦或播放位置，网格内编辑音符");
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    void show(MusicProject project, int track, int page, int lowPitch, int step,
            boolean eraser, MusicProject.Note selected, List<MusicProject.Note> generated) {
        this.project = project;
        this.track = track;
        this.page = page;
        this.lowPitch = lowPitch;
        this.step = step;
        this.eraser = eraser;
        this.selected = selected;
        this.generated = generated;
        invalidate();
    }

    void playhead(int tick, boolean running) {
        if (tick != cursor || running != this.running) {
            cursor = tick;
            this.running = running;
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (project == null || getHeight() <= gridTop || getWidth() <= labelWidth) {
            return;
        }
        int bars = visibleBars();
        float barWidth = (getWidth() - labelWidth) / bars;
        float rowHeight = rowHeight();
        canvas.drawColor(colors.white);
        fill(canvas, 0, 0, labelWidth, getHeight(), colors.rail);
        fill(canvas, labelWidth, 0, getWidth(), chordBottom, colors.paper);
        fill(canvas, labelWidth, chordBottom, getWidth(), gridTop, colors.rail);
        label(canvas, "和弦", labelWidth / 2, chordBottom / 2, 10, colors.secondary, true);
        label(canvas, "拍", labelWidth / 2, (chordBottom + gridTop) / 2,
                9, colors.secondary, false);

        for (int row = 0; row < ROWS; row++) {
            int pitch = lowPitch + ROWS - 1 - row;
            float top = gridTop + row * rowHeight;
            boolean dark = PianoView.isBlack(pitch);
            if (dark) {
                fill(canvas, labelWidth, top, getWidth(), top + rowHeight, colors.accidental);
            }
            line(canvas, 0, top, getWidth(), top, colors.border, .7f);
            if (!dark || rowHeight >= 12 * density) {
                label(canvas, PITCH_NAMES[pitch], labelWidth / 2, top + rowHeight / 2,
                        pitch % 12 == 0 ? 10 : 9, dark ? colors.secondary : colors.ink,
                        pitch % 12 == 0);
            }
        }

        for (int bar = 0; bar < bars; bar++) {
            float left = labelWidth + bar * barWidth;
            line(canvas, left, 0, left, getHeight(), colors.strongBorder, 1);
            Harmony.Chord chord = project.chords[page + bar];
            int cardFill = chord == null ? colors.white : colors.softAccent;
            float first = left + 5 * density;
            float last = left + barWidth - 5 * density;
            rounded(canvas, first, 4 * density, last, chordBottom - 4 * density,
                    cardFill, colors.border, 4);
            label(canvas, BAR_NAMES[page + bar], first + 15 * density, chordBottom / 2,
                    10, colors.secondary, false);
            label(canvas, chord == null ? "＋ 和弦" : chord.symbol(),
                    (first + last) / 2, chordBottom / 2, 14, colors.accent, chord != null);

            for (int offset = 0; offset < MusicProject.BAR; offset += step) {
                float x = left + barWidth * offset / MusicProject.BAR;
                boolean beat = offset % MusicProject.PPQ == 0;
                if (offset != 0) {
                    line(canvas, x, beat ? chordBottom : gridTop, x, getHeight(),
                            beat ? colors.strongBorder : colors.border, beat ? .85f : .6f);
                }
                if (beat) {
                    label(canvas, BEAT_NAMES[offset / MusicProject.PPQ], x + 10 * density,
                            (chordBottom + gridTop) / 2, 9, colors.secondary, false);
                }
            }
        }
        line(canvas, 0, chordBottom, getWidth(), chordBottom, colors.border, 1);
        line(canvas, 0, gridTop, getWidth(), gridTop, colors.strongBorder, 1);

        canvas.save();
        canvas.clipRect(labelWidth + 1, gridTop, getWidth(), getHeight());
        for (MusicProject.Note note : generated) {
            drawNote(canvas, note.start, note.pitch, note.length, false, true);
        }
        for (MusicProject.Note note : project.tracks.get(track).notes) {
            if (!dragging || note != touched) {
                drawNote(canvas, note.start, note.pitch, note.length, note == selected, false);
            }
        }
        if (dragging && touched != null) {
            drawNote(canvas, dragTick, dragPitch, dragLength, true, false);
        }
        if (cursor >= page * MusicProject.BAR && cursor < (page + bars) * MusicProject.BAR) {
            float x = Math.max(labelWidth + 2 * density, xFor(cursor));
            canvas.restore();
            line(canvas, x, chordBottom, x, getHeight(), colors.accent, running ? 1.7f : 1);
            marker.reset();
            marker.moveTo(x - 4 * density, chordBottom);
            marker.lineTo(x + 4 * density, chordBottom);
            marker.lineTo(x, chordBottom + 6 * density);
            marker.close();
            paint.setColor(colors.accent);
            canvas.drawPath(marker, paint);
        } else {
            canvas.restore();
        }
    }

    private void drawNote(Canvas canvas, int start, int pitch, int length,
            boolean selected, boolean ghost) {
        int first = page * MusicProject.BAR;
        if (pitch < lowPitch || pitch >= lowPitch + ROWS
                || start + length <= first || start >= first + visibleBars() * MusicProject.BAR) {
            return;
        }
        float left = xFor(start) + density;
        float right = Math.max(left + 2 * density, xFor(start + length) - density);
        float rowHeight = rowHeight();
        float top = gridTop + (lowPitch + ROWS - 1 - pitch) * rowHeight + density;
        float bottom = top + rowHeight - 2 * density;
        int fill = ghost ? colors.rail : (selected ? colors.accent : colors.track[track]);
        rounded(canvas, left, top, right, bottom, fill,
                ghost ? colors.strongBorder : selected ? colors.ink : fill, 2);
        if (selected && right - left >= 12 * density) {
            line(canvas, right - 3 * density, top + 2 * density, right - 3 * density,
                    bottom - 2 * density, colors.white, 1);
        }
        if (right - left > 30 * density && rowHeight >= 13 * density && !ghost) {
            label(canvas, PITCH_NAMES[pitch], (left + right) / 2, (top + bottom) / 2,
                    8, colors.white, false);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (project == null) {
            return false;
        }
        float x = event.getX();
        float y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = x;
                downY = y;
                touched = x >= labelWidth && y >= gridTop ? hit(x, y) : null;
                stretching = touched != null && xFor(touched.end()) - x < 9 * density
                        && xFor(touched.end()) - xFor(touched.start) > 20 * density;
                dragging = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (touched != null && !eraser && (dragging
                        || Math.abs(x - downX) + Math.abs(y - downY) > 7 * density)) {
                    dragging = true;
                    int shift = Math.round((x - downX) / pixelsPerTick() / step) * step;
                    if (stretching) {
                        dragTick = touched.start;
                        dragPitch = touched.pitch;
                        dragLength = MusicProject.clamp(touched.length + shift,
                                Math.min(step, project.end() - dragTick), project.end() - dragTick);
                    } else {
                        dragTick = MusicProject.clamp(touched.start + shift, 0,
                                project.end() - touched.length);
                        dragPitch = pitchAt(y);
                        dragLength = touched.length;
                    }
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                performClick();
                boolean moved = dragging;
                dragging = false;
                if (moved) {
                    editor.move(touched, dragTick, dragPitch, dragLength);
                } else if (downX >= labelWidth && x >= labelWidth
                        && Math.abs(x - downX) + Math.abs(y - downY) < 24 * density) {
                    int tick = tickAt(x);
                    if (downY < chordBottom) {
                        editor.chord(tick / MusicProject.BAR);
                    } else if (downY < gridTop) {
                        editor.seek(tick / step * step);
                    } else if (touched != null) {
                        editor.tap(touched);
                    } else if (!eraser) {
                        editor.empty(tick / step * step, pitchAt(y));
                    }
                }
                touched = null;
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                touched = null;
                dragging = false;
                invalidate();
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private MusicProject.Note hit(float x, float y) {
        List<MusicProject.Note> notes = project.tracks.get(track).notes;
        int pitch = pitchAt(y);
        for (int index = notes.size() - 1; index >= 0; index--) {
            MusicProject.Note note = notes.get(index);
            if (note.pitch == pitch && x >= xFor(note.start) - density
                    && x <= Math.max(xFor(note.end()), xFor(note.start) + 3 * density)) {
                return note;
            }
        }
        return null;
    }

    private int pitchAt(float y) {
        int row = MusicProject.clamp((int) ((y - gridTop) / rowHeight()), 0, ROWS - 1);
        return lowPitch + ROWS - 1 - row;
    }

    private int tickAt(float x) {
        int first = page * MusicProject.BAR;
        return MusicProject.clamp(first + (int) ((x - labelWidth) / pixelsPerTick()),
                first, first + visibleBars() * MusicProject.BAR - 1);
    }

    private float xFor(int tick) {
        return labelWidth + (tick - page * MusicProject.BAR) * pixelsPerTick();
    }

    private int visibleBars() {
        return Math.min(2, project.chords.length - page);
    }

    private float pixelsPerTick() {
        return (getWidth() - labelWidth) / (visibleBars() * MusicProject.BAR);
    }

    private float rowHeight() {
        return (getHeight() - gridTop) / ROWS;
    }

    private void label(Canvas canvas, String text, float x, float y, int sp, int color, boolean bold) {
        paint.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        paint.setColor(color);
        paint.setTextSize(sp * density);
        paint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(text, x, y - (paint.ascent() + paint.descent()) / 2, paint);
    }

    private void line(Canvas canvas, float x, float y, float endX, float endY, int color, float dp) {
        paint.setColor(color);
        paint.setStrokeWidth(Math.max(1f, dp * density));
        canvas.drawLine(x, y, endX, endY, paint);
    }

    private void fill(Canvas canvas, float left, float top, float right, float bottom, int color) {
        paint.setColor(color);
        canvas.drawRect(left, top, right, bottom, paint);
    }

    private void rounded(Canvas canvas, float left, float top, float right, float bottom,
            int fill, int border, int radius) {
        paint.setColor(fill);
        canvas.drawRoundRect(left, top, right, bottom, radius * density, radius * density, paint);
        paint.setColor(border);
        paint.setStrokeWidth(density);
        paint.setStyle(Paint.Style.STROKE);
        canvas.drawRoundRect(left, top, right, bottom, radius * density, radius * density, paint);
        paint.setStyle(Paint.Style.FILL);
    }
}
