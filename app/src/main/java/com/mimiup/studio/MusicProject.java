package com.mimiup.studio;

import java.util.ArrayList;
import java.util.UUID;

final class MusicProject {
    static final int PPQ = 480;
    static final int BAR = PPQ * 4;
    static final int MAX_BARS = 128;
    static final int MAX_TRACKS = 4;
    static final int MAX_NOTES = 4096;
    static final int MIN_BPM = 40;
    static final int MAX_BPM = 240;

    final String id;
    String name;
    int bpm = 92;
    boolean metronome;
    Harmony.Pattern pattern = Harmony.Pattern.FLOW;
    Harmony.Chord[] chords = new Harmony.Chord[8];
    final ArrayList<Track> tracks = new ArrayList<>(MAX_TRACKS);

    MusicProject(String id, String name) {
        this.id = id;
        this.name = name;
    }

    static MusicProject blank() {
        MusicProject project = new MusicProject(UUID.randomUUID().toString(), "未命名乐曲");
        project.tracks.add(new Track("和弦伴奏", Tone.WARM));
        project.tracks.add(new Track("旋律", Tone.FELT));
        return project;
    }

    static MusicProject example() {
        MusicProject project = blank();
        project.name = "晨光草稿";
        project.setChords(Harmony.PRESETS[0].chords);
        int[][] phrase = {
            {0, 480, 67}, {480, 240, 69}, {720, 240, 72}, {960, 480, 69},
            {1500, 360, 67}, {1920, 480, 64}, {2400, 240, 67}, {2640, 240, 69},
            {2880, 720, 67}, {3720, 120, 64}, {3840, 480, 62}, {4320, 360, 67},
            {4800, 720, 69}, {5760, 480, 72}, {6240, 240, 71}, {6480, 240, 69},
            {6720, 960, 64}
        };
        for (int[] note : phrase) {
            project.tracks.get(1).notes.add(new Note(note[0], note[1], note[2], 84));
        }
        return project;
    }

    MusicProject copy() {
        return copy(id);
    }

    MusicProject importedCopy() {
        return copy(UUID.randomUUID().toString());
    }

    private MusicProject copy(String id) {
        MusicProject copy = new MusicProject(id, name);
        copy.bpm = bpm;
        copy.metronome = metronome;
        copy.pattern = pattern;
        copy.chords = chords.clone();
        for (Track track : tracks) {
            Track target = new Track(track.name, track.tone);
            target.muted = track.muted;
            target.notes.addAll(track.notes);
            copy.tracks.add(target);
        }
        return copy;
    }

    int end() {
        return chords.length * BAR;
    }

    void setChords(Harmony.Chord[] sequence) {
        for (int bar = 0; bar < chords.length; bar++) {
            chords[bar] = sequence[bar % sequence.length];
        }
    }

    void resize(int bars) {
        Harmony.Chord[] resized = new Harmony.Chord[bars];
        System.arraycopy(chords, 0, resized, 0, Math.min(bars, chords.length));
        chords = resized;
        for (Track track : tracks) {
            for (int index = track.notes.size() - 1; index >= 0; index--) {
                Note note = track.notes.get(index);
                if (note.start >= end()) {
                    track.notes.remove(index);
                } else if (note.end() > end()) {
                    track.notes.set(index, new Note(note.start, end() - note.start,
                            note.pitch, note.velocity));
                }
            }
        }
    }

    static int clamp(int value, int low, int high) {
        return Math.max(low, Math.min(high, value));
    }

    static String pitchName(int pitch) {
        return Harmony.ROOTS[pitch % 12] + (pitch / 12 - 1);
    }

    enum Tone {
        WARM("柔光三角", 0),
        FELT("毡音钢琴", 0),
        BRIGHT("明亮立式", 1);

        String label;
        final int midiProgram;

        Tone(String label, int midiProgram) {
            this.label = label;
            this.midiProgram = midiProgram;
        }

        static {
            WARM.label = "温润三角钢琴";
            FELT.label = "绒毡弱音钢琴";
            BRIGHT.label = "圆润音乐厅钢琴";
        }
    }

    static final class Track {
        String name;
        Tone tone;
        boolean muted;
        final ArrayList<Note> notes = new ArrayList<>();

        Track(String name, Tone tone) {
            this.name = name;
            this.tone = tone;
        }
    }

    static final class Note {
        final int start;
        final int length;
        final int pitch;
        final int velocity;

        Note(int start, int length, int pitch, int velocity) {
            this.start = start;
            this.length = length;
            this.pitch = pitch;
            this.velocity = velocity;
        }

        int end() {
            return start + length;
        }
    }
}
