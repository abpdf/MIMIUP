package com.mimiup.studio;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class StudioActivity extends Activity {
    private static final int OPEN_PROJECT = 20;
    private static final int EXPORT_PROJECT = 21;
    private static final int EXPORT_MIDI = 22;
    private static final int HISTORY_LIMIT = 24;
    private static final int[] STEPS = {480, 240, 120};
    static final String[] DIVISIONS = {"1/4", "1/8", "1/16"};

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScheduledThreadPoolExecutor io = new ScheduledThreadPoolExecutor(1);
    private final ArrayDeque<MusicProject> undo = new ArrayDeque<>();
    private final ArrayDeque<MusicProject> redo = new ArrayDeque<>();
    private final SparseArray<HeldKey> heldKeys = new SparseArray<>();
    private final Runnable transportPulse = this::updateTransport;
    private final Runnable clearNotice = this::updateStatus;
    private final Runnable releaseFocus = this::releaseFocusIfIdle;

    private SharedPreferences preferences;
    private StudioColors colors;
    private StudioDialogs dialogs;
    private MusicProject project;
    private ProjectFiles files;
    private AudioEngine audio;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private boolean focusHeld;
    private boolean destroyed;
    private ScheduledFuture<?> pendingSave;
    private long revision;
    private long savedRevision;
    private boolean saveFailed;
    private int pendingDocumentRequest;
    private Uri pendingDocument;
    private String notice = "";
    private long noticeUntil;

    private AudioEngine.Playback playback;
    private AudioEngine.Playback preview;
    private MusicProject takeBefore;
    private int takeTrack;
    private boolean takeChanged;

    private int track = 1;
    private int page;
    private int cursor;
    private int octave = 4;
    private int division = 2;
    private int lastStatusBeat = -1;
    private boolean eraser;
    private MusicProject.Note selected;
    private List<MusicProject.Note> generated = Collections.emptyList();

    private LinearLayout trackList;
    private RollView roll;
    private PianoView piano;
    private TextView projectTitle;
    private TextView playButton;
    private TextView stopButton;
    private TextView recordButton;
    private TextView tempoButton;
    private TextView barsButton;
    private TextView metroButton;
    private TextView undoButton;
    private TextView redoButton;
    private TextView addTrackButton;
    private TextView previousButton;
    private TextView rangeButton;
    private TextView nextButton;
    private TextView gridButton;
    private TextView toolButton;
    private TextView octaveName;
    private TextView status;
    private TextView contextLabel;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        io.setRemoveOnCancelPolicy(true);
        preferences = getSharedPreferences("studio", MODE_PRIVATE);
        boolean einkDevice = (Build.MODEL + " " + Build.DEVICE + " " + Build.PRODUCT)
                .toUpperCase(Locale.ROOT).contains("EDP106");
        colors = new StudioColors(preferences.getBoolean("ink_screen", einkDevice));
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        audioManager = getSystemService(AudioManager.class);
        focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setOnAudioFocusChangeListener(this::focusChanged, main)
                .build();
        audio = new AudioEngine(getAssets(), message -> main.post(() -> {
            if (!destroyed) {
                haltTransport();
                tell(message);
            }
        }));
        files = new ProjectFiles(getApplicationContext());
        dialogs = new StudioDialogs(this);
        if (state != null) {
            track = state.getInt("track", 1);
            cursor = state.getInt("cursor");
            octave = state.getInt("octave", 4);
            division = state.getInt("division", 2);
        }
        FrameLayout splash = new FrameLayout(this);
        splash.setBackgroundColor(colors.paper);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.mimiup_icon);
        splash.addView(icon, new FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER));
        setContentView(splash);
        immersive();
        io.execute(() -> {
            MusicProject restored = null;
            boolean error = false;
            try {
                if (files.hasAutosave()) {
                    restored = files.recover();
                }
            } catch (Exception invalid) {
                android.util.Log.w("MIMIUP", "Could not recover active project", invalid);
                error = true;
            }
            MusicProject opened = restored == null ? MusicProject.example() : restored;
            boolean first = restored == null && !error;
            boolean failed = error;
            main.post(() -> {
                if (destroyed) {
                    return;
                }
                project = opened;
                normalize();
                page = pageFor(cursor);
                buildStudio();
                if (first) {
                    dirty();
                } else if (failed) {
                    saveFailed = true;
                    tell("上次打开的工程无法恢复，已载入示例");
                }
                if (pendingDocument != null) {
                    handleDocument(pendingDocumentRequest, pendingDocument);
                    pendingDocument = null;
                }
            });
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putInt("cursor", cursor);
        state.putInt("track", track);
        state.putInt("octave", octave);
        state.putInt("division", division);
        super.onSaveInstanceState(state);
    }

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) {
            immersive();
        }
    }

    @Override
    protected void onPause() {
        haltTransport();
        if (piano != null) {
            piano.releaseAll();
        }
        audio.silence();
        abandonFocus();
        flushSave();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        main.removeCallbacksAndMessages(null);
        audio.close();
        io.shutdown();
        super.onDestroy();
    }

    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    MusicProject project() {
        return project;
    }

    StudioColors colors() {
        return colors;
    }

    int activeTrack() {
        return track;
    }

    int cursor() {
        return cursor;
    }

    int lowPitch() {
        return Math.max(21, (octave + 1) * 12);
    }

    int step() {
        return STEPS[division];
    }

    MusicProject.Note selected() {
        return selected;
    }

    int dp(float amount) {
        return Math.round(amount * getResources().getDisplayMetrics().density);
    }

    private void buildStudio() {
        boolean compact = getResources().getConfiguration().screenWidthDp < 720;
        int railWidth = compact ? 118 : 156;
        int keyboardHeight = getResources().getConfiguration().screenHeightDp < 400 ? 73 : 94;
        LinearLayout root = column();
        root.setBackgroundColor(colors.paper);
        root.addView(makeHeader(railWidth, compact), matchWidth(54));
        root.addView(rule(), matchWidth(1));

        LinearLayout middle = row();
        root.addView(middle, new LinearLayout.LayoutParams(-1, 0, 1));
        middle.addView(makeTrackRail(), new LinearLayout.LayoutParams(dp(railWidth), -1));
        middle.addView(rule(), new LinearLayout.LayoutParams(dp(1), -1));

        LinearLayout editor = column();
        middle.addView(editor, new LinearLayout.LayoutParams(0, -1, 1));
        editor.addView(makeEditorToolbar(compact), matchWidth(40));
        editor.addView(rule(), matchWidth(1));
        roll = new RollView(this, colors, new RollView.Editor() {
            @Override public void chord(int bar) {
                haltTransport();
                dialogs.chord(bar);
            }
            @Override public void seek(int tick) {
                seekTo(tick);
            }
            @Override public void empty(int tick, int pitch) {
                addNote(new MusicProject.Note(tick, Math.min(step() * 2, project.end() - tick),
                        pitch, 83));
            }
            @Override public void tap(MusicProject.Note note) {
                if (eraser) {
                    deleteNote(note);
                } else if (selected == note) {
                    haltTransport();
                    dialogs.editNote(note);
                } else {
                    selected = note;
                    updateRoll();
                    updateToolbar();
                    audition(new int[]{note.pitch}, project.tracks.get(track).tone);
                }
            }
            @Override public void move(MusicProject.Note note, int tick, int pitch, int length) {
                replaceNote(note, new MusicProject.Note(tick, length, pitch, note.velocity));
            }
        });
        editor.addView(roll, new LinearLayout.LayoutParams(-1, 0, 1));

        root.addView(rule(), matchWidth(1));
        LinearLayout keys = row();
        keys.setBackgroundColor(colors.rail);
        keys.addView(makeKeyboardRail(), new LinearLayout.LayoutParams(dp(railWidth), -1));
        keys.addView(rule(), new LinearLayout.LayoutParams(dp(1), -1));
        piano = new PianoView(this, colors, new PianoView.Keys() {
            @Override public void down(int pointer, int pitch) {
                keyDown(pointer, pitch);
            }
            @Override public void up(int pointer) {
                keyUp(pointer);
            }
        });
        keys.addView(piano, new LinearLayout.LayoutParams(0, -1, 1));
        root.addView(keys, matchWidth(keyboardHeight));
        root.addView(rule(), matchWidth(1));
        root.addView(makeFooter(), matchWidth(23));
        setContentView(root);
        refresh();
        immersive();
    }

    private LinearLayout makeHeader(int railWidth, boolean compact) {
        LinearLayout header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8), 0, dp(8), 0);
        LinearLayout brand = row();
        brand.setGravity(Gravity.CENTER_VERTICAL);
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.mimiup_icon);
        brand.addView(mark, new LinearLayout.LayoutParams(dp(34), dp(34)));
        LinearLayout names = column();
        names.setPadding(dp(8), 0, dp(3), 0);
        names.addView(label("MIMIUP", 17, colors.ink, true), matchWidth(-2));
        projectTitle = label(project.name, 11, colors.secondary, false);
        projectTitle.setSingleLine(true);
        projectTitle.setEllipsize(TextUtils.TruncateAt.END);
        names.addView(projectTitle, matchWidth(-2));
        brand.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
        brand.setOnClickListener(view -> dialogs.renameProject());
        brand.setFocusable(true);
        brand.setContentDescription("工程名称");
        header.addView(brand, new LinearLayout.LayoutParams(dp(railWidth - 10), -1));

        playButton = headerControl(header, "▶", "播放", compact ? 35 : 49, this::play);
        stopButton = headerControl(header, "■", "停止", 32, this::haltTransport);
        recordButton = headerControl(header, "● 录音", "录音", compact ? 52 : 64, this::record);
        space(header, compact ? 2 : 8);
        tempoButton = headerControl(header, "", "调整速度", compact ? 56 : 70, dialogs::tempo);
        barsButton = headerControl(header, "", "调整小节数", compact ? 49 : 65, dialogs::bars);
        metroButton = headerControl(header, "节拍器", "节拍器", compact ? 53 : 66, this::toggleMetronome);
        header.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        undoButton = headerControl(header, "↶", "撤销", 32, this::undo);
        redoButton = headerControl(header, "↷", "恢复", 32, this::redo);
        headerControl(header, "文件", "文件操作", compact ? 44 : 56, dialogs::fileMenu);
        return header;
    }

    private LinearLayout makeTrackRail() {
        LinearLayout rail = column();
        rail.setBackgroundColor(colors.rail);
        LinearLayout title = row();
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setPadding(dp(10), 0, dp(6), 0);
        TextView name = label("音轨", 13, colors.ink, true);
        title.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        addTrackButton = control("＋", "添加钢琴音轨", this::addTrack);
        title.addView(addTrackButton, new LinearLayout.LayoutParams(dp(32), dp(30)));
        rail.addView(title, matchWidth(40));
        rail.addView(rule(), matchWidth(1));
        ScrollView tracks = new ScrollView(this);
        tracks.setFillViewport(false);
        tracks.setOverScrollMode(View.OVER_SCROLL_NEVER);
        trackList = column();
        trackList.setPadding(dp(6), dp(5), dp(6), dp(5));
        tracks.addView(trackList, new ScrollView.LayoutParams(-1, -2));
        rail.addView(tracks, new LinearLayout.LayoutParams(-1, 0, 1));
        return rail;
    }

    private LinearLayout makeEditorToolbar(boolean compact) {
        LinearLayout toolbar = row();
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(5), 0, dp(5), 0);
        toolbarControl(toolbar, "模板", "和弦模板", compact ? 42 : 52, dialogs::templates);
        toolbarControl(toolbar, "配和弦", "自动配和弦", compact ? 55 : 67, dialogs::generate);
        toolbarControl(toolbar, "变和弦为律", "变和弦为律", compact ? 84 : 100, dialogs::patterns);
        toolbar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        previousButton = toolbarControl(toolbar, "‹", "上一页小节", 28, () -> turnPage(-2));
        rangeButton = toolbarControl(toolbar, "", "跳到小节", compact ? 47 : 61, dialogs::jump);
        nextButton = toolbarControl(toolbar, "›", "下一页小节", 28, () -> turnPage(2));
        gridButton = toolbarControl(toolbar, DIVISIONS[division], "网格精度", compact ? 43 : 51,
                dialogs::grid);
        toolButton = toolbarControl(toolbar, "画笔", "音符工具", compact ? 50 : 66, dialogs::tools);
        return toolbar;
    }

    private LinearLayout makeKeyboardRail() {
        LinearLayout rail = column();
        rail.setGravity(Gravity.CENTER);
        TextView title = label("虚拟钢琴", 12, colors.ink, true);
        title.setGravity(Gravity.CENTER);
        rail.addView(title, new LinearLayout.LayoutParams(-1, dp(20)));
        LinearLayout octaveControls = row();
        octaveControls.setGravity(Gravity.CENTER);
        octaveControls.addView(control("−", "降低一个八度", () -> changeOctave(-1)),
                new LinearLayout.LayoutParams(dp(30), dp(30)));
        octaveName = label("C4", 12, colors.ink, true);
        octaveName.setGravity(Gravity.CENTER);
        octaveControls.addView(octaveName, new LinearLayout.LayoutParams(dp(30), dp(30)));
        octaveControls.addView(control("＋", "提高一个八度", () -> changeOctave(1)),
                new LinearLayout.LayoutParams(dp(30), dp(30)));
        rail.addView(octaveControls, matchWidth(33));
        return rail;
    }

    private LinearLayout makeFooter() {
        LinearLayout line = row();
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(10), 0, dp(10), 0);
        status = label("", 10, colors.secondary, false);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        line.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        contextLabel = label("", 10, colors.secondary, false);
        contextLabel.setSingleLine(true);
        line.addView(contextLabel, new LinearLayout.LayoutParams(-2, -2));
        return line;
    }

    private TextView headerControl(LinearLayout parent, String text, String description, int width,
            Runnable action) {
        TextView view = control(text, description, action);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(width), dp(35));
        size.leftMargin = dp(3);
        parent.addView(view, size);
        return view;
    }

    private TextView toolbarControl(LinearLayout parent, String text, String description, int width,
            Runnable action) {
        TextView view = control(text, description, action);
        view.setTextSize(12);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(width), dp(30));
        size.leftMargin = dp(2);
        parent.addView(view, size);
        return view;
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        return row;
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private LinearLayout.LayoutParams matchWidth(int height) {
        return new LinearLayout.LayoutParams(-1, height < 0 ? height : dp(height));
    }

    private TextView label(String value, int size, int color, boolean bold) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setIncludeFontPadding(false);
        if (bold) {
            text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        return text;
    }

    private TextView control(String value, String description, Runnable action) {
        TextView button = label(value, 13, colors.ink, true);
        button.setSingleLine(true);
        button.setGravity(Gravity.CENTER);
        button.setContentDescription(description);
        button.setFocusable(true);
        button.setOnClickListener(view -> action.run());
        paintButton(button, colors.white, colors.ink);
        return button;
    }

    private void paintButton(TextView button, int background, int text) {
        button.setTextColor(text);
        button.setBackground(shape(background, colors.border, 6));
    }

    private GradientDrawable shape(int background, int border, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(background);
        drawable.setCornerRadius(dp(radius));
        drawable.setStroke(dp(1), border);
        return drawable;
    }

    private View rule() {
        View rule = new View(this);
        rule.setBackgroundColor(colors.border);
        return rule;
    }

    private void space(LinearLayout row, int width) {
        row.addView(new View(this), new LinearLayout.LayoutParams(dp(width), 1));
    }

    private void refresh() {
        normalize();
        generated = track == 0 ? Harmony.accompaniment(project) : Collections.emptyList();
        projectTitle.setText(project.name);
        projectTitle.setContentDescription("重命名工程 " + project.name);
        renderTracks();
        updateRoll();
        updateToolbar();
        updateStatus();
    }

    private void normalize() {
        track = MusicProject.clamp(track, 0, project.tracks.size() - 1);
        cursor = MusicProject.clamp(cursor, 0, project.end() - 1);
        page = Math.min(page, pageFor(project.end() - 1));
        octave = MusicProject.clamp(octave, 0, 7);
        division = MusicProject.clamp(division, 0, STEPS.length - 1);
    }

    private void renderTracks() {
        trackList.removeAllViews();
        for (int index = 0; index < project.tracks.size(); index++) {
            MusicProject.Track item = project.tracks.get(index);
            int which = index;
            LinearLayout card = row();
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(dp(4), 0, dp(2), 0);
            card.setBackground(shape(index == track ? colors.softAccent : colors.white,
                    index == track ? colors.strongBorder : colors.border, 6));
            View swatch = new View(this);
            swatch.setBackground(shape(item.muted ? colors.border : colors.track[index],
                    item.muted ? colors.border : colors.track[index], 2));
            card.addView(swatch, new LinearLayout.LayoutParams(dp(3), dp(22)));
            LinearLayout info = column();
            info.setPadding(dp(6), 0, 0, 0);
            TextView title = label(item.name, 12, colors.ink, index == track);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(title, matchWidth(-2));
            TextView details = label(item.muted ? "已静音" : item.tone.label, 10,
                    colors.secondary, false);
            details.setSingleLine(true);
            details.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(details, matchWidth(-2));
            card.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
            Runnable options = () -> dialogs.track(which);
            TextView more = label("⋯", 17, colors.ink, true);
            more.setGravity(Gravity.CENTER);
            more.setContentDescription(item.name + "设置");
            more.setFocusable(true);
            more.setOnClickListener(view -> options.run());
            card.addView(more, new LinearLayout.LayoutParams(dp(24), -1));
            card.setOnClickListener(view -> selectTrack(which));
            card.setOnLongClickListener(view -> {
                options.run();
                return true;
            });
            card.setContentDescription(item.name + "，" + (item.muted ? "已静音" : item.tone.label));
            card.setFocusable(true);
            LinearLayout.LayoutParams bound = matchWidth(43);
            bound.bottomMargin = dp(4);
            trackList.addView(card, bound);
        }
    }

    private void updateRoll() {
        roll.show(project, track, page, lowPitch(), step(), eraser, selected, generated);
        drawPosition();
    }

    private void updateToolbar() {
        boolean playing = playback != null;
        boolean recording = takeBefore != null;
        playButton.setSelected(playing && !recording);
        recordButton.setSelected(recording);
        stopButton.setEnabled(playing);
        recordButton.setText(recording ? "■ 录音" : "● 录音");
        paintButton(playButton, colors.accent, colors.white);
        paintButton(stopButton, playing ? colors.white : colors.paper,
                playing ? colors.ink : colors.secondary);
        paintButton(recordButton, recording ? colors.record : colors.white,
                recording ? colors.white : colors.record);
        tempoButton.setText(project.bpm + " BPM");
        barsButton.setText(project.chords.length + " 小节");
        metroButton.setSelected(project.metronome);
        metroButton.setContentDescription(project.metronome ? "关闭节拍器" : "打开节拍器");
        paintButton(metroButton, project.metronome ? colors.accent : colors.white,
                project.metronome ? colors.white : colors.ink);
        undoButton.setEnabled(!undo.isEmpty() || recording);
        redoButton.setEnabled(!redo.isEmpty() && !recording);
        undoButton.setTextColor(undoButton.isEnabled() ? colors.ink : colors.strongBorder);
        redoButton.setTextColor(redoButton.isEnabled() ? colors.ink : colors.strongBorder);
        addTrackButton.setEnabled(project.tracks.size() < MusicProject.MAX_TRACKS);
        addTrackButton.setTextColor(addTrackButton.isEnabled() ? colors.ink : colors.strongBorder);
        previousButton.setEnabled(page > 0);
        nextButton.setEnabled(page + 2 < project.chords.length);
        previousButton.setTextColor(previousButton.isEnabled() ? colors.ink : colors.strongBorder);
        nextButton.setTextColor(nextButton.isEnabled() ? colors.ink : colors.strongBorder);
        String first = barNumber(page + 1);
        rangeButton.setText(page + 1 < project.chords.length ? first + "–" + barNumber(page + 2) : first);
        gridButton.setText(DIVISIONS[division]);
        toolButton.setText(eraser ? "橡皮" : selected == null ? "画笔" : "音符");
        paintButton(toolButton, eraser || selected != null ? colors.softAccent : colors.white, colors.ink);
        octaveName.setText(MusicProject.pitchName(lowPitch()));
        piano.setOctave(octave);
    }

    private static String barNumber(int number) {
        return number < 10 ? "0" + number : Integer.toString(number);
    }

    private void updateStatus() {
        if (status == null) {
            return;
        }
        int tick = playback == null ? cursor : Math.min(playback.position, project.end() - 1);
        lastStatusBeat = tick / MusicProject.PPQ;
        String position = barNumber(tick / MusicProject.BAR + 1) + "." + (lastStatusBeat % 4 + 1);
        String transport = takeBefore != null ? "录音中" : playback == null ? "位置" : "播放中";
        String save = saveFailed ? "自动保存失败" : savedRevision == revision ? "已自动保存" : "正在保存";
        if (SystemClock.uptimeMillis() < noticeUntil) {
            save = notice;
        }
        status.setText(transport + "  " + position + "    ·    " + save);
        MusicProject.Track active = project.tracks.get(track);
        String arrangement = track == 0 ? project.pattern.label : active.tone.label;
        contextLabel.setText(active.name + "  /  " + arrangement + "    ·    4/4");
    }

    void tell(String message) {
        notice = message;
        noticeUntil = SystemClock.uptimeMillis() + 3200;
        main.removeCallbacks(clearNotice);
        main.postDelayed(clearNotice, 3250);
        updateStatus();
        if (status == null) {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        }
    }

    private void dirty() {
        revision++;
        saveFailed = false;
        if (pendingSave != null) {
            pendingSave.cancel(false);
        }
        pendingSave = scheduleSave(290);
        updateStatus();
    }

    private void flushSave() {
        if (pendingSave != null) {
            pendingSave.cancel(false);
            pendingSave = null;
        }
        if (project != null && revision != savedRevision) {
            scheduleSave(0);
        }
    }

    private ScheduledFuture<?> scheduleSave(long delay) {
        MusicProject snapshot = project.copy();
        long writing = revision;
        return io.schedule(() -> {
            boolean success;
            try {
                files.autosave(snapshot);
                success = true;
            } catch (Exception error) {
                android.util.Log.w("MIMIUP", "Could not autosave project", error);
                success = false;
            }
            boolean written = success;
            main.post(() -> {
                if (destroyed || writing != revision) {
                    return;
                }
                if (written) {
                    savedRevision = writing;
                }
                saveFailed = !written;
                updateStatus();
            });
        }, delay, TimeUnit.MILLISECONDS);
    }

    private void remember(MusicProject prior) {
        undo.addLast(prior);
        if (undo.size() > HISTORY_LIMIT) {
            undo.removeFirst();
        }
        redo.clear();
    }

    private void change(Runnable action) {
        haltTransport();
        remember(project.copy());
        action.run();
        refresh();
        dirty();
    }

    private void undo() {
        haltTransport();
        if (!undo.isEmpty()) {
            redo.addLast(project);
            project = undo.removeLast();
            selected = null;
            refresh();
            dirty();
        }
    }

    private void redo() {
        haltTransport();
        if (!redo.isEmpty()) {
            undo.addLast(project);
            project = redo.removeLast();
            selected = null;
            refresh();
            dirty();
        }
    }

    private void selectTrack(int index) {
        if (track != index) {
            if (takeBefore != null) {
                haltTransport();
            }
            piano.releaseAll();
            track = index;
            selected = null;
            refresh();
        }
    }

    private void addTrack() {
        if (project.tracks.size() < MusicProject.MAX_TRACKS) {
            change(() -> {
                int index = project.tracks.size();
                project.tracks.add(new MusicProject.Track("钢琴 " + (index + 1), MusicProject.Tone.WARM));
                track = index;
                selected = null;
            });
        }
    }

    void setTone(int index, MusicProject.Tone tone) {
        if (project.tracks.get(index).tone != tone) {
            change(() -> project.tracks.get(index).tone = tone);
        }
    }

    void renameTrack(int index, String name) {
        if (!project.tracks.get(index).name.equals(name)) {
            change(() -> project.tracks.get(index).name = name);
        }
    }

    void muteTrack(int index) {
        change(() -> {
            MusicProject.Track item = project.tracks.get(index);
            item.muted = !item.muted;
        });
    }

    void deleteTrack(int index) {
        if (index > 0) {
            change(() -> {
                project.tracks.remove(index);
                if (track >= index) {
                    track = Math.max(0, track - 1);
                }
                selected = null;
            });
        }
    }

    void renameProject(String name) {
        if (!project.name.equals(name)) {
            change(() -> project.name = name);
        }
    }

    void setTempo(int bpm) {
        if (project.bpm != bpm) {
            change(() -> project.bpm = bpm);
        }
    }

    void setBars(int bars) {
        if (project.chords.length != bars) {
            change(() -> {
                project.resize(bars);
                selected = null;
            });
        }
    }

    void setChord(int bar, Harmony.Chord chord) {
        Harmony.Chord current = project.chords[bar];
        if (current == null ? chord != null : !current.matches(chord)) {
            change(() -> project.chords[bar] = chord);
        }
    }

    void applyChords(Harmony.Chord[] chords) {
        change(() -> project.setChords(chords));
    }

    void setPattern(Harmony.Pattern pattern) {
        if (project.pattern != pattern) {
            change(() -> project.pattern = pattern);
        }
    }

    void setDivision(int division) {
        this.division = division;
        updateToolbar();
        updateRoll();
    }

    int division() {
        return division;
    }

    void setEraser(boolean active) {
        eraser = active;
        selected = null;
        updateRoll();
        updateToolbar();
    }

    private void changeOctave(int direction) {
        octave = MusicProject.clamp(octave + direction, 0, 7);
        selected = null;
        updateToolbar();
        updateRoll();
    }

    void addNote(MusicProject.Note note) {
        if (project.tracks.get(track).notes.size() >= MusicProject.MAX_NOTES) {
            tell("这一轨的音符已满");
            return;
        }
        change(() -> {
            project.tracks.get(track).notes.add(note);
            showNote(note);
        });
        audition(new int[]{note.pitch}, project.tracks.get(track).tone);
    }

    void replaceNote(MusicProject.Note before, MusicProject.Note after) {
        int index = project.tracks.get(track).notes.indexOf(before);
        if (index >= 0 && (before.pitch != after.pitch || before.start != after.start
                || before.length != after.length || before.velocity != after.velocity)) {
            change(() -> {
                project.tracks.get(track).notes.set(index, after);
                showNote(after);
            });
            audition(new int[]{after.pitch}, project.tracks.get(track).tone);
        } else if (index >= 0) {
            selected = before;
            updateRoll();
            updateToolbar();
        }
    }

    private void showNote(MusicProject.Note note) {
        selected = note;
        cursor = note.start;
        page = pageFor(cursor);
        int base = lowPitch();
        if (note.pitch < base || note.pitch > base + 12) {
            octave = MusicProject.clamp(note.pitch / 12 - 1, 0, 7);
        }
    }

    void deleteNote(MusicProject.Note note) {
        if (project.tracks.get(track).notes.contains(note)) {
            change(() -> {
                project.tracks.get(track).notes.remove(note);
                selected = null;
            });
        }
    }

    void seekTo(int tick) {
        haltTransport();
        cursor = MusicProject.clamp(tick, 0, project.end() - 1);
        page = pageFor(cursor);
        selected = null;
        updateRoll();
        updateToolbar();
        updateStatus();
    }

    private void turnPage(int direction) {
        int target = page + direction;
        if (target >= 0 && target < project.chords.length) {
            seekTo(target * MusicProject.BAR);
        }
    }

    private static int pageFor(int tick) {
        return (tick / MusicProject.BAR) / 2 * 2;
    }

    private void toggleMetronome() {
        if (takeBefore != null) {
            project.metronome = !project.metronome;
            takeBefore.metronome = project.metronome;
        } else {
            remember(project.copy());
            project.metronome = !project.metronome;
        }
        audio.setMetronome(project.metronome);
        updateToolbar();
        dirty();
    }

    private void play() {
        if (playback == null) {
            beginTransport(false);
        } else {
            haltTransport();
        }
    }

    private void record() {
        if (takeBefore != null) {
            haltTransport();
        } else {
            haltTransport();
            beginTransport(true);
        }
    }

    private void beginTransport(boolean recording) {
        stopPreview();
        if (!requestFocus()) {
            return;
        }
        if (recording) {
            piano.releaseAll();
            takeBefore = project.copy();
            takeTrack = track;
            takeChanged = false;
        }
        playback = audio.play(project.copy(), cursor);
        updateToolbar();
        updateTransport();
    }

    void haltTransport() {
        main.removeCallbacks(transportPulse);
        stopPreview();
        if (playback == null) {
            return;
        }
        AudioEngine.Playback stopped = playback;
        audio.stop(stopped);
        playback = null;
        finishTake(stopped.position);
        cursor = Math.min(project.end() - 1, stopped.position);
        page = pageFor(cursor);
        updateRoll();
        updateToolbar();
        updateStatus();
        releaseFocusSoon(220);
    }

    private void updateTransport() {
        if (playback == null) {
            return;
        }
        if (playback.finished) {
            AudioEngine.Playback done = playback;
            playback = null;
            finishTake(done.position);
            cursor = done.position >= project.end() ? done.from : done.position;
            page = pageFor(cursor);
            updateRoll();
            updateToolbar();
            updateStatus();
            releaseFocusSoon(220);
            return;
        }
        int position = Math.min(project.end() - 1, playback.position);
        int visible = pageFor(position);
        if (page != visible) {
            page = visible;
            updateRoll();
            updateToolbar();
        } else {
            drawPosition();
        }
        if (lastStatusBeat != position / MusicProject.PPQ) {
            updateStatus();
        }
        main.postDelayed(transportPulse, colors.inkScreen ? 100 : 38);
    }

    private void drawPosition() {
        int tick = cursor;
        if (playback != null) {
            tick = playback.position;
            if (colors.inkScreen) {
                tick = Math.max(playback.from, tick / MusicProject.PPQ * MusicProject.PPQ);
            }
        }
        roll.playhead(tick, playback != null);
    }

    private static final class HeldKey {
        final int id;
        final int pitch;
        int start;

        HeldKey(int id, int pitch, int start) {
            this.id = id;
            this.pitch = pitch;
            this.start = start;
        }
    }

    private void keyDown(int pointer, int pitch) {
        if (requestFocus()) {
            int id = audio.keyOn(pitch, project.tracks.get(track).tone, 90);
            int tick = takeBefore != null && playback != null ? playback.position : -1;
            heldKeys.put(pointer, new HeldKey(id, pitch, tick));
        }
    }

    private void keyUp(int pointer) {
        HeldKey key = heldKeys.get(pointer);
        if (key == null) {
            return;
        }
        heldKeys.remove(pointer);
        audio.keyOff(key.id);
        if (takeBefore != null && playback != null && capture(key, playback.position)) {
            updateRoll();
            dirty();
        }
        releaseFocusSoon(180);
    }

    private boolean capture(HeldKey key, int stop) {
        if (key.start < 0 || key.start >= project.end()) {
            return false;
        }
        MusicProject.Track target = project.tracks.get(takeTrack);
        if (target.notes.size() >= MusicProject.MAX_NOTES) {
            tell("这一轨的音符已满");
            return false;
        }
        int duration = Math.min(project.end() - key.start, Math.max(16, stop - key.start));
        target.notes.add(new MusicProject.Note(key.start, duration, key.pitch, 90));
        key.start = -1;
        takeChanged = true;
        return true;
    }

    private void finishTake(int end) {
        if (takeBefore == null) {
            return;
        }
        for (int index = 0; index < heldKeys.size(); index++) {
            capture(heldKeys.valueAt(index), end);
        }
        if (takeChanged) {
            remember(takeBefore);
            dirty();
        }
        takeBefore = null;
        takeChanged = false;
    }

    void audition(int[] pitches, MusicProject.Tone tone) {
        if (requestFocus()) {
            audio.preview(pitches, tone);
            releaseFocusSoon(460);
        }
    }

    void auditionPattern(Harmony.Pattern pattern) {
        haltTransport();
        if (!requestFocus()) {
            return;
        }
        MusicProject example = MusicProject.blank();
        example.resize(1);
        example.bpm = project.bpm;
        example.chords[0] = project.chords[cursor / MusicProject.BAR];
        if (example.chords[0] == null) {
            example.chords[0] = new Harmony.Chord(0, Harmony.Quality.MAJOR);
        }
        example.pattern = pattern;
        example.tracks.get(0).tone = project.tracks.get(0).tone;
        preview = audio.play(example, 0);
        releaseFocusSoon(4 * 60_000 / project.bpm + 280);
    }

    void stopPreview() {
        if (preview != null) {
            audio.stop(preview);
            preview = null;
            releaseFocusSoon(180);
        }
    }

    private boolean requestFocus() {
        main.removeCallbacks(releaseFocus);
        if (!focusHeld) {
            focusHeld = audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            if (!focusHeld) {
                tell("系统音频正忙");
            }
        }
        return focusHeld;
    }

    private void focusChanged(int change) {
        if (change < 0 && focusHeld) {
            haltTransport();
            if (piano != null) {
                piano.releaseAll();
            }
            audio.silence();
            abandonFocus();
        }
    }

    private void releaseFocusSoon(long delay) {
        main.removeCallbacks(releaseFocus);
        main.postDelayed(releaseFocus, delay);
    }

    private void releaseFocusIfIdle() {
        if (playback == null && heldKeys.size() == 0 && (preview == null || preview.finished)) {
            preview = null;
            abandonFocus();
        } else if (preview != null && !preview.finished) {
            releaseFocusSoon(300);
        }
    }

    private void abandonFocus() {
        main.removeCallbacks(releaseFocus);
        if (focusHeld) {
            focusHeld = false;
            audioManager.abandonAudioFocusRequest(focusRequest);
        }
    }

    void toggleInkScreen() {
        if (piano != null) {
            piano.releaseAll();
        }
        boolean next = !colors.inkScreen;
        preferences.edit().putBoolean("ink_screen", next).apply();
        colors = new StudioColors(next);
        buildStudio();
        tell(next ? "墨水屏模式已开启" : "彩色模式已开启");
    }

    void newProject() {
        openProject(MusicProject.blank(), "已新建工程");
    }

    private void openProject(MusicProject next, String message) {
        haltTransport();
        piano.releaseAll();
        flushSave();
        project = next;
        undo.clear();
        redo.clear();
        selected = null;
        track = Math.min(next.tracks.size() - 1, 1);
        cursor = 0;
        page = 0;
        octave = 4;
        refresh();
        dirty();
        tell(message);
    }

    void saveProject() {
        haltTransport();
        dirty();
        flushSave();
    }

    void browseLibrary() {
        flushSave();
        io.execute(() -> {
            List<ProjectFiles.Entry> entries = files.list();
            main.post(() -> {
                if (!destroyed) {
                    if (entries.isEmpty()) {
                        tell("设备上还没有已保存的工程");
                    } else {
                        dialogs.library(entries);
                    }
                }
            });
        });
    }

    void loadLocal(ProjectFiles.Entry entry) {
        io.execute(() -> {
            try {
                MusicProject loaded = files.load(entry);
                main.post(() -> {
                    if (!destroyed) {
                        openProject(loaded, "已载入 " + loaded.name);
                    }
                });
            } catch (Exception error) {
                fileError("载入工程失败", error);
            }
        });
    }

    void openDocument() {
        haltTransport();
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        launchPicker(intent, OPEN_PROJECT);
    }

    void createDocument(boolean midi) {
        haltTransport();
        String filename = project.name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .setType(midi ? "audio/midi" : "application/octet-stream");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.putExtra(Intent.EXTRA_TITLE, filename + (midi ? ".mid" : ".mimiup"));
        launchPicker(intent, midi ? EXPORT_MIDI : EXPORT_PROJECT);
    }

    private void launchPicker(Intent intent, int code) {
        try {
            startActivityForResult(intent, code);
        } catch (android.content.ActivityNotFoundException error) {
            tell("系统文件选择器不可用");
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        if (project == null) {
            pendingDocumentRequest = request;
            pendingDocument = data.getData();
        } else {
            handleDocument(request, data.getData());
        }
    }

    private void handleDocument(int request, Uri uri) {
        if (request == OPEN_PROJECT) {
            io.execute(() -> {
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    if (input == null) {
                        throw new IOException("无法读取文件");
                    }
                    MusicProject loaded = ProjectFiles.decode(input).importedCopy();
                    main.post(() -> {
                        if (!destroyed && project != null) {
                            openProject(loaded, "已导入 " + loaded.name);
                        }
                    });
                } catch (Exception error) {
                    fileError("打开工程文件失败", error);
                }
            });
        } else if (request == EXPORT_PROJECT || request == EXPORT_MIDI) {
            MusicProject snapshot = project.copy();
            io.execute(() -> {
                try (OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
                    if (output == null) {
                        throw new IOException("无法写入文件");
                    }
                    if (request == EXPORT_MIDI) {
                        MidiExporter.write(snapshot, output);
                    } else {
                        ProjectFiles.encode(snapshot, output);
                    }
                } catch (Exception error) {
                    fileError("导出失败", error);
                    return;
                }
                main.post(() -> {
                    if (!destroyed) {
                        tell(request == EXPORT_MIDI ? "MIDI 已导出" : "工程文件已导出");
                    }
                });
            });
        }
    }

    private void fileError(String summary, Exception error) {
        android.util.Log.w("MIMIUP", summary, error);
        main.post(() -> {
            if (!destroyed) {
                dialogs.error(summary, error instanceof IOException ? error.getMessage() : null);
            }
        });
    }
}
