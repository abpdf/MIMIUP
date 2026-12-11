package com.mimiup.studio;

import android.app.AlertDialog;
import android.content.Context;
import android.text.InputFilter;
import android.text.InputType;
import android.text.util.Linkify;
import android.text.method.LinkMovementMethod;
import android.view.View;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.text.DateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

final class StudioDialogs {
    private final StudioActivity studio;

    StudioDialogs(StudioActivity studio) {
        this.studio = studio;
    }

    void renameProject() {
        text("工程名称", studio.project().name, studio::renameProject);
    }

    void tempo() {
        number("速度（BPM）", studio.project().bpm, MusicProject.MIN_BPM, MusicProject.MAX_BPM,
                studio::setTempo);
    }

    void bars() {
        number("全曲小节数", studio.project().chords.length, 1, MusicProject.MAX_BARS, size -> {
            if (size < studio.project().chords.length) {
                show(builder().setTitle("缩短全曲")
                        .setMessage("超出新长度的和弦和音符将被移除。可以撤销这次操作。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("缩短", (dialog, which) -> studio.setBars(size)));
            } else {
                studio.setBars(size);
            }
        });
    }

    void jump() {
        number("跳到小节", studio.cursor() / MusicProject.BAR + 1, 1, studio.project().chords.length,
                bar -> studio.seekTo((bar - 1) * MusicProject.BAR));
    }

    void grid() {
        show(builder().setTitle("网格精度")
                .setSingleChoiceItems(StudioActivity.DIVISIONS, studio.division(), (dialog, which) -> {
                    studio.setDivision(which);
                    dialog.dismiss();
                })
                .setNegativeButton("取消", null));
    }

    void tools() {
        studio.haltTransport();
        MusicProject.Note note = studio.selected();
        String[] options = note == null
                ? new String[]{"画笔（点按写入音符）", "橡皮（点按移除音符）", "精确添加音符"}
                : new String[]{"画笔（点按写入音符）", "橡皮（点按移除音符）", "精确添加音符",
                    "编辑选中音符", "移除选中音符"};
        choose("音符工具", options, which -> {
            switch (which) {
                case 0: studio.setEraser(false); break;
                case 1: studio.setEraser(true); break;
                case 2: editNote(null); break;
                case 3: editNote(note); break;
                case 4: studio.deleteNote(note); break;
            }
        });
    }

    void track(int index) {
        MusicProject.Track track = studio.project().tracks.get(index);
        String mute = track.muted ? "解除静音" : "静音";
        String[] options = index == 0 ? new String[]{"钢琴音色", "重命名", mute}
                : new String[]{"钢琴音色", "重命名", mute, "删除音轨"};
        choose(track.name, options, which -> {
            switch (which) {
                case 0: tone(index); break;
                case 1: text("音轨名称", track.name, name -> studio.renameTrack(index, name)); break;
                case 2: studio.muteTrack(index); break;
                case 3:
                    show(builder().setTitle("删除 " + track.name)
                            .setMessage("这条音轨上的音符也会被删除。可以撤销这次操作。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("删除", (dialog, item) -> studio.deleteTrack(index)));
                    break;
            }
        });
    }

    private void tone(int index) {
        MusicProject.Tone[] tones = MusicProject.Tone.values();
        String[] names = new String[tones.length];
        for (int tone = 0; tone < tones.length; tone++) {
            names[tone] = tones[tone].label;
        }
        int[] selected = {studio.project().tracks.get(index).tone.ordinal()};
        show(builder().setTitle("钢琴音色")
                .setSingleChoiceItems(names, selected[0], (dialog, which) -> selected[0] = which)
                .setNeutralButton("试听", null)
                .setNegativeButton("取消", null)
                .setPositiveButton("应用", (dialog, which) -> studio.setTone(index, tones[selected[0]])),
                dialog -> dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(
                        view -> studio.audition(new int[]{60, 67, 72}, tones[selected[0]])));
    }

    void editNote(MusicProject.Note note) {
        studio.haltTransport();
        AlertDialog.Builder form = builder().setTitle(note == null ? "添加音符" : "编辑音符");
        Context context = form.getContext();
        LinearLayout body = panel(context);
        int position = note == null ? studio.cursor() : note.start;
        int pitch = note == null ? studio.lowPitch() : note.pitch;
        int length = note == null ? Math.min(studio.step() * 2,
                studio.project().end() - position) : note.length;
        String[] pitches = new String[88];
        for (int index = 0; index < pitches.length; index++) {
            pitches[index] = MusicProject.pitchName(21 + index);
        }
        LinearLayout first = fields(context, body);
        LinearLayout second = fields(context, body);
        LinearLayout third = fields(context, body);
        Spinner pitchField = spinner(context, field(first, "音高"), pitches, pitch - 21);
        EditText bar = input(context, field(first, "小节"),
                Integer.toString(position / MusicProject.BAR + 1), InputType.TYPE_CLASS_NUMBER);
        int decimals = InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL;
        EditText beat = input(context, field(second, "起拍（首拍为 1）"),
                beats(1 + (double) (position % MusicProject.BAR) / MusicProject.PPQ), decimals);
        EditText duration = input(context, field(second, "时值（拍）"),
                beats((double) length / MusicProject.PPQ), decimals);
        EditText velocity = input(context, field(third, "力度（1–127）"),
                Integer.toString(note == null ? 83 : note.velocity), InputType.TYPE_CLASS_NUMBER);
        form.setView(scroll(context, body)).setNegativeButton("取消", null)
                .setPositiveButton("保存", null);
        if (note != null) {
            form.setNeutralButton("移除", (dialog, which) -> studio.deleteNote(note));
        }
        show(form, dialog -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int maxBars = studio.project().chords.length;
            Integer barValue = readInt(bar, 1, maxBars);
            Integer power = readInt(velocity, 1, 127);
            Double beatValue = readDecimal(beat, 1, 4.999);
            Double durationValue = readDecimal(duration, .002, maxBars * 4);
            if (barValue == null || power == null || beatValue == null || durationValue == null) {
                return;
            }
            int start = (barValue - 1) * MusicProject.BAR
                    + Math.min(MusicProject.BAR - 1,
                            (int) Math.round((beatValue - 1) * MusicProject.PPQ));
            int ticks = Math.max(1, (int) Math.round(durationValue * MusicProject.PPQ));
            if (start + ticks > studio.project().end()) {
                duration.setError("时值超出了全曲长度");
                return;
            }
            MusicProject.Note updated = new MusicProject.Note(start, ticks,
                    pitchField.getSelectedItemPosition() + 21, power);
            dialog.dismiss();
            if (note == null) {
                studio.addNote(updated);
            } else {
                studio.replaceNote(note, updated);
            }
        }));
    }

    private String beats(double number) {
        return String.format(Locale.ROOT, "%.3f", number).replaceFirst("\\.?0+$", "");
    }

    void chord(int bar) {
        AlertDialog.Builder form = builder().setTitle("第 " + (bar + 1) + " 小节的和弦");
        Context context = form.getContext();
        Harmony.Chord chord = studio.project().chords[bar];
        LinearLayout body = panel(context);
        LinearLayout fields = fields(context, body);
        Spinner root = spinner(context, field(fields, "根音"), Harmony.ROOTS,
                chord == null ? 0 : chord.root);
        Harmony.Quality[] qualities = Harmony.Quality.values();
        String[] names = new String[qualities.length];
        for (int index = 0; index < qualities.length; index++) {
            names[index] = qualities[index].label
                    + (qualities[index].suffix.isEmpty() ? "" : "  " + qualities[index].suffix);
        }
        Spinner quality = spinner(context, field(fields, "种类"), names,
                chord == null ? 0 : chord.quality.ordinal());
        form.setView(body).setNegativeButton("取消", null).setPositiveButton("应用",
                (dialog, which) -> studio.setChord(bar, pickedChord(root, quality)));
        if (chord != null) {
            form.setNeutralButton("移除", (dialog, which) -> studio.setChord(bar, null));
        }
        TextView preview = action(context, body, "试听和弦");
        preview.setOnClickListener(view -> {
            Harmony.Chord picked = pickedChord(root, quality);
            studio.audition(Harmony.voicing(picked, null), studio.project().tracks.get(0).tone);
        });
        show(form);
    }

    private Harmony.Chord pickedChord(Spinner root, Spinner type) {
        return new Harmony.Chord(root.getSelectedItemPosition(),
                Harmony.Quality.values()[type.getSelectedItemPosition()]);
    }

    void templates() {
        studio.haltTransport();
        String[] labels = new String[Harmony.PRESETS.length];
        for (int index = 0; index < labels.length; index++) {
            labels[index] = Harmony.PRESETS[index].name + "\n" + Harmony.PRESETS[index].symbols();
        }
        int[] selected = {0};
        show(builder().setTitle("和弦模板")
                .setSingleChoiceItems(labels, 0, (dialog, which) -> selected[0] = which)
                .setNegativeButton("取消", null)
                .setPositiveButton("应用到全曲",
                        (dialog, which) -> studio.applyChords(Harmony.PRESETS[selected[0]].chords)));
    }

    void generate() {
        studio.haltTransport();
        AlertDialog.Builder form = builder().setTitle("自动配和弦");
        Context context = form.getContext();
        LinearLayout body = panel(context);
        LinearLayout row = fields(context, body);
        String[] keys = new String[24];
        for (int pitch = 0; pitch < 12; pitch++) {
            keys[pitch] = Harmony.ROOTS[pitch] + " 大调";
            keys[pitch + 12] = Harmony.ROOTS[pitch] + "m 小调";
        }
        Spinner key = spinner(context, field(row, "调性"), keys, 0);
        Spinner pattern = spinner(context, field(row, "进行"), Harmony.PROGRESSIONS, 0);
        TextView result = description(context, body, "");
        Runnable update = () -> result.setText(new Harmony.Preset("", generated(key, pattern)).symbols());
        AdapterView.OnItemSelectedListener listener = new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                update.run();
            }

            @Override public void onNothingSelected(AdapterView<?> parent) {}
        };
        key.setOnItemSelectedListener(listener);
        pattern.setOnItemSelectedListener(listener);
        update.run();
        show(form.setView(body).setNegativeButton("取消", null)
                .setPositiveButton("应用到全曲",
                        (dialog, which) -> studio.applyChords(generated(key, pattern))));
    }

    private Harmony.Chord[] generated(Spinner key, Spinner pattern) {
        int chosen = key.getSelectedItemPosition();
        return Harmony.generate(chosen % 12, chosen >= 12, pattern.getSelectedItemPosition());
    }

    void patterns() {
        studio.haltTransport();
        Harmony.Pattern[] patterns = Harmony.Pattern.values();
        String[] names = new String[patterns.length];
        for (int index = 0; index < patterns.length; index++) {
            names[index] = patterns[index].label + "\n" + patterns[index].detail;
        }
        int[] chosen = {studio.project().pattern.ordinal()};
        show(builder().setTitle("变和弦为律")
                .setSingleChoiceItems(names, chosen[0], (dialog, which) -> chosen[0] = which)
                .setNeutralButton("试听", null)
                .setNegativeButton("取消", null)
                .setPositiveButton("应用", (dialog, which) -> studio.setPattern(patterns[chosen[0]])),
                dialog -> {
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(
                            view -> studio.auditionPattern(patterns[chosen[0]]));
                    dialog.setOnDismissListener(ignored -> studio.stopPreview());
                });
    }

    void fileMenu() {
        studio.haltTransport();
        String ink = studio.colors().inkScreen ? "关闭墨水屏模式" : "开启墨水屏模式";
        choose("文件与设置", new String[]{"新建空白工程", "保存到设备", "载入设备上的工程",
                    "导出工程文件", "打开工程文件", "导出 MIDI", ink, "操作指南",
                    "声音来源与授权"},
                which -> {
                    switch (which) {
                        case 0: studio.newProject(); break;
                        case 1: studio.saveProject(); break;
                        case 2: studio.browseLibrary(); break;
                        case 3: studio.createDocument(false); break;
                        case 4: studio.openDocument(); break;
                        case 5: studio.createDocument(true); break;
                        case 6: studio.toggleInkScreen(); break;
                        case 7: guide(); break;
                        case 8: attribution(); break;
                    }
                });
    }

    private void attribution() {
        Context context = studio;
        LinearLayout body = panel(context);
        TextView notice = description(context, body,
                "随附的钢琴录音来自 FluidR3 GM、Musyng Kite 与 FatBoy。" +
                "MIMIUP 将录音重采样并重新编排成三种钢琴音色。" +
                "这些衍生采样依据 Creative Commons Attribution ShareAlike 3.0 许可提供。" +
                "\n\nFluidR3 GM 原采样按 Creative Commons Attribution 3.0 US 授权。" +
                "\nMusyng Kite 与 FatBoy 原采样按 Creative Commons Attribution ShareAlike 3.0 授权。" +
                "\n\n采样处理时使用 MIDI.js Soundfonts 仓库中的 MP3 录音，固定版本为 044fab8。" +
                "\n\nSoundFont 录音来源\nhttps://github.com/gleitz/midi-js-soundfonts/tree/044fab8e1456bfafc5776e86dfd6bb8697149aef" +
                "\nFluidR3 GM 许可\nhttps://creativecommons.org/licenses/by/3.0/us/" +
                "\nMusyng Kite 与 FatBoy 许可\nhttps://creativecommons.org/licenses/by-sa/3.0/");
        notice.setTextSize(13);
        notice.setTextColor(studio.colors().secondary);
        notice.setAutoLinkMask(Linkify.WEB_URLS);
        notice.setLinksClickable(true);
        notice.setMovementMethod(LinkMovementMethod.getInstance());
        notice.setTextIsSelectable(true);
        show(builder().setTitle("声音来源与授权").setView(scroll(context, body))
                .setPositiveButton("完成", null));
    }

    void library(List<ProjectFiles.Entry> entries) {
        String[] labels = new String[entries.size()];
        DateFormat format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT);
        for (int index = 0; index < labels.length; index++) {
            ProjectFiles.Entry entry = entries.get(index);
            labels[index] = entry.name + "\n" + format.format(new Date(entry.file.lastModified()));
        }
        choose("设备上的工程", labels, which -> studio.loadLocal(entries.get(which)));
    }

    private void guide() {
        show(builder().setTitle("操作指南").setMessage(
                "和弦卡片可逐小节编辑。用模板或自动配和弦填充全曲，再用「变和弦为律」调整左手伴奏。\n\n"
                + "点卷帘空格写音，拖动已有音符改变位置和音高，拖动右端调整时值。再点一下已选音符可精确编辑。\n\n"
                + "点拍号行设置播放位置。开始录音后弹奏下方琴键，停止时整段录音可一次撤销。音轨右侧的菜单可换钢琴音色。\n\n"
                + "工程会自动保存到设备。文件菜单可以载入已保存的工程、交换工程文件或导出 MIDI。")
                .setPositiveButton("完成", null));
    }

    void error(String summary, String detail) {
        AlertDialog.Builder error = builder().setTitle(summary).setPositiveButton("确定", null);
        if (detail != null && !detail.isEmpty()) {
            error.setMessage(detail);
        }
        show(error);
    }

    private void choose(String title, String[] labels, IntConsumer action) {
        show(builder().setTitle(title).setItems(labels, (dialog, which) -> action.accept(which))
                .setNegativeButton("取消", null));
    }

    private void number(String title, int current, int min, int max, IntConsumer apply) {
        AlertDialog.Builder form = builder().setTitle(title);
        Context context = form.getContext();
        LinearLayout body = panel(context);
        EditText value = input(context, body, Integer.toString(current), InputType.TYPE_CLASS_NUMBER);
        value.setSelectAllOnFocus(true);
        value.setHint(min + "–" + max);
        show(form.setView(body).setNegativeButton("取消", null).setPositiveButton("确定", null),
                dialog -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                    Integer parsed = readInt(value, min, max);
                    if (parsed != null) {
                        dialog.dismiss();
                        apply.accept(parsed);
                    }
                }));
    }

    private Integer readInt(EditText input, int min, int max) {
        try {
            int parsed = Integer.parseInt(input.getText().toString().trim());
            if (parsed >= min && parsed <= max) {
                return parsed;
            }
        } catch (NumberFormatException ignored) {
            // The same range message covers empty and invalid input.
        }
        input.setError("请输入 " + min + "–" + max + " 的整数");
        return null;
    }

    private Double readDecimal(EditText input, double min, double max) {
        try {
            double parsed = Double.parseDouble(input.getText().toString().trim().replace(',', '.'));
            if (parsed >= min && parsed <= max) {
                return parsed;
            }
        } catch (NumberFormatException ignored) {
            // The same range message covers empty and invalid input.
        }
        input.setError("请输入 " + min + "–" + max + " 的数值");
        return null;
    }

    private void text(String title, String current, Consumer<String> apply) {
        AlertDialog.Builder form = builder().setTitle(title);
        Context context = form.getContext();
        LinearLayout body = panel(context);
        EditText value = input(context, body, current, InputType.TYPE_CLASS_TEXT);
        value.setFilters(new InputFilter[]{new InputFilter.LengthFilter(48)});
        value.setSelectAllOnFocus(true);
        show(form.setView(body).setNegativeButton("取消", null).setPositiveButton("确定", null),
                dialog -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                    String name = value.getText().toString().trim();
                    if (name.isEmpty()) {
                        value.setError("请输入名称");
                    } else {
                        dialog.dismiss();
                        apply.accept(name);
                    }
                }));
    }

    private AlertDialog.Builder builder() {
        return new AlertDialog.Builder(studio,
                studio.colors().inkScreen ? R.style.InkDialogTheme : R.style.PaperDialogTheme);
    }

    private void show(AlertDialog.Builder builder) {
        show(builder, null);
    }

    private void show(AlertDialog.Builder builder, Consumer<AlertDialog> onShow) {
        AlertDialog dialog = builder.create();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        if (studio.colors().inkScreen) {
            dialog.getWindow().setWindowAnimations(0);
        }
        if (onShow != null) {
            dialog.setOnShowListener(ignored -> onShow.accept(dialog));
        }
        dialog.show();
    }

    private LinearLayout panel(Context context) {
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(studio.dp(24), studio.dp(12), studio.dp(24), studio.dp(6));
        return content;
    }

    private ScrollView scroll(Context context, View content) {
        ScrollView scroll = new ScrollView(context);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.addView(content);
        return scroll;
    }

    private LinearLayout fields(Context context, LinearLayout body) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        body.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    private LinearLayout field(LinearLayout row, String caption) {
        LinearLayout column = new LinearLayout(row.getContext());
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(0, 0, studio.dp(8), 0);
        row.addView(column, new LinearLayout.LayoutParams(0, -2, 1));
        description(row.getContext(), column, caption).setTextSize(12);
        return column;
    }

    private TextView description(Context context, LinearLayout parent, String label) {
        TextView text = new TextView(context);
        text.setText(label);
        text.setTextSize(14);
        text.setTextColor(studio.colors().secondary);
        parent.addView(text, new LinearLayout.LayoutParams(-1, -2));
        return text;
    }

    private TextView action(Context context, LinearLayout parent, String label) {
        android.widget.Button button = new android.widget.Button(context, null,
                android.R.attr.borderlessButtonStyle);
        button.setText(label);
        button.setTextColor(studio.colors().accent);
        parent.addView(button, new LinearLayout.LayoutParams(-2, studio.dp(42)));
        return button;
    }

    private EditText input(Context context, LinearLayout parent, String current, int type) {
        EditText field = new EditText(context);
        field.setTextSize(17);
        field.setSingleLine(true);
        field.setInputType(type);
        field.setText(current);
        field.setSelectAllOnFocus(true);
        parent.addView(field, new LinearLayout.LayoutParams(-1, studio.dp(40)));
        return field;
    }

    private Spinner spinner(Context context, LinearLayout parent, String[] values, int selection) {
        Spinner spinner = new Spinner(context, Spinner.MODE_DROPDOWN);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(context, android.R.layout.simple_spinner_item, values);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(selection);
        parent.addView(spinner, new LinearLayout.LayoutParams(-1, studio.dp(42)));
        return spinner;
    }
}
