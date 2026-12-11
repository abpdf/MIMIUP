package com.mimiup.studio;

import java.util.ArrayList;
import java.util.Arrays;

final class Harmony {
    static final String[] ROOTS = {"C", "C♯", "D", "E♭", "E", "F",
            "F♯", "G", "A♭", "A", "B♭", "B"};

    enum Quality {
        MAJOR("", "大三和弦", 0, 4, 7),
        MINOR("m", "小三和弦", 0, 3, 7),
        SUS2("sus2", "挂二和弦", 0, 2, 7),
        SUS4("sus4", "挂四和弦", 0, 5, 7),
        MAJ7("maj7", "大七和弦", 0, 4, 7, 11),
        MIN7("m7", "小七和弦", 0, 3, 7, 10),
        DOM7("7", "属七和弦", 0, 4, 7, 10),
        ADD9("add9", "加九和弦", 0, 4, 7, 14),
        DIM("dim", "减三和弦", 0, 3, 6);

        final String suffix;
        final String label;
        final int[] intervals;

        Quality(String suffix, String label, int... intervals) {
            this.suffix = suffix;
            this.label = label;
            this.intervals = intervals;
        }
    }

    static final class Chord {
        final int root;
        final Quality quality;
        private final String text;

        Chord(int root, Quality quality) {
            this.root = root;
            this.quality = quality;
            text = ROOTS[root] + quality.suffix;
        }

        String symbol() {
            return text;
        }

        boolean matches(Chord other) {
            return other != null && root == other.root && quality == other.quality;
        }
    }

    enum Pattern {
        BLOCK("柱式和弦", "每小节一起按下，保持长音"),
        FLOW("流水分解", "八分音符依次弹开和弦，低音落在第一拍"),
        PULSE("低音与和弦", "低音与较轻的和弦交替"),
        SPREAD("交错琶音", "低音留白，高音在反拍回答");

        final String label;
        final String detail;

        Pattern(String label, String detail) {
            this.label = label;
            this.detail = detail;
        }
    }

    static final class Preset {
        final String name;
        final Chord[] chords;

        Preset(String name, Chord... chords) {
            this.name = name;
            this.chords = chords;
        }

        String symbols() {
            StringBuilder text = new StringBuilder();
            for (Chord chord : chords) {
                if (text.length() > 0) {
                    text.append("  ·  ");
                }
                text.append(chord.symbol());
            }
            return text.toString();
        }
    }

    static final Preset[] PRESETS = {
        new Preset("主歌 · MIMI", chord(5, Quality.SUS2), major(0),
                chord(7, Quality.SUS4), chord(9, Quality.MIN7)),
        new Preset("Buildup · MIMI", chord(5, Quality.SUS2), major(0),
                chord(7, Quality.SUS4), chord(4, Quality.DOM7)),
        new Preset("副歌 / 高潮 · MIMI", chord(9, Quality.MIN7), chord(5, Quality.SUS2),
                chord(7, Quality.SUS4), chord(0, Quality.SUS2)),
        new Preset("卡农进行 · C 大调", major(0), major(7), minor(9), minor(4),
                major(5), major(0), major(5), major(7)),
        new Preset("流行四和弦 · C 大调", major(0), major(7), minor(9), major(5)),
        new Preset("小调循环 · A 小调", minor(9), major(5), major(0), major(7))
    };

    static final String[] PROGRESSIONS = {"流行循环", "抒情循环", "属七收束"};

    private static final int[][] MAJOR_DEGREES = {
        {0, 4, 5, 3}, {3, 0, 4, 5}, {0, 5, 1, 4}
    };
    private static final int[][] MINOR_DEGREES = {
        {0, 5, 2, 6}, {5, 2, 6, 0}, {0, 3, 5, 4}
    };
    private static final int[] MAJOR_SCALE = {0, 2, 4, 5, 7, 9, 11};
    private static final int[] MINOR_SCALE = {0, 2, 3, 5, 7, 8, 10};
    private static final Quality[] MAJOR_QUALITIES = {
        Quality.MAJOR, Quality.MINOR, Quality.MINOR, Quality.MAJOR,
        Quality.MAJOR, Quality.MINOR, Quality.DIM
    };
    private static final Quality[] MINOR_QUALITIES = {
        Quality.MINOR, Quality.DIM, Quality.MAJOR, Quality.MINOR,
        Quality.MINOR, Quality.MAJOR, Quality.MAJOR
    };

    static Chord[] generate(int tonic, boolean minor, int progression) {
        int[] scale = minor ? MINOR_SCALE : MAJOR_SCALE;
        Quality[] qualities = minor ? MINOR_QUALITIES : MAJOR_QUALITIES;
        int[] degrees = (minor ? MINOR_DEGREES : MAJOR_DEGREES)[progression];
        Chord[] result = new Chord[degrees.length];
        for (int index = 0; index < degrees.length; index++) {
            int degree = degrees[index];
            Quality quality = qualities[degree];
            if (progression == 1 && quality == Quality.MAJOR) {
                quality = Quality.SUS2;
            } else if (progression == 1 && quality == Quality.MINOR) {
                quality = Quality.MIN7;
            } else if (progression == 2 && index == degrees.length - 1) {
                quality = Quality.DOM7;
            }
            result[index] = chord((tonic + scale[degree]) % 12, quality);
        }
        return result;
    }

    static ArrayList<MusicProject.Note> accompaniment(MusicProject project) {
        ArrayList<MusicProject.Note> notes = new ArrayList<>();
        int[] previous = null;
        for (int bar = 0; bar < project.chords.length; bar++) {
            Chord chord = project.chords[bar];
            if (chord == null) {
                continue;
            }
            int[] pitches = voicing(chord, previous);
            previous = pitches;
            int bass = 36 + chord.root;
            int start = bar * MusicProject.BAR;
            switch (project.pattern) {
                case BLOCK:
                    add(notes, start, 1730, bass, 69);
                    stack(notes, start, 1730, pitches, 63);
                    break;
                case FLOW:
                    add(notes, start, 810, bass, 73);
                    for (int slot = 1; slot < 8; slot++) {
                        int voice = slot <= pitches.length ? slot - 1
                                : Math.floorMod(2 * pitches.length - 1 - slot, pitches.length);
                        int tick = start + slot * 240;
                        add(notes, tick, Math.min(465, start + MusicProject.BAR - tick),
                                pitches[voice], slot % 2 == 0 ? 57 : 64);
                    }
                    break;
                case PULSE:
                    add(notes, start, 430, bass, 71);
                    stack(notes, start + 480, 390, pitches, 57);
                    add(notes, start + 960, 440, bass + 12, 61);
                    stack(notes, start + 1440, 390, pitches, 62);
                    break;
                case SPREAD:
                    add(notes, start, 690, bass, 72);
                    add(notes, start + 240, 550, pitches[0], 60);
                    add(notes, start + 720, 410, pitches[pitches.length - 1], 66);
                    add(notes, start + 960, 560, bass + 12, 54);
                    add(notes, start + 1200, 460, pitches[1], 57);
                    add(notes, start + 1560, 360, pitches[pitches.length - 1], 62);
                    break;
            }
        }
        return notes;
    }

    static int[] voicing(Chord chord, int[] previous) {
        int count = chord.quality.intervals.length;
        int[] best = new int[count];
        int bestCost = Integer.MAX_VALUE;
        for (int octave = 36; octave <= 60; octave += 12) {
            for (int inversion = 0; inversion < count; inversion++) {
                int[] pitches = new int[count];
                for (int index = 0; index < count; index++) {
                    int degree = index + inversion;
                    pitches[index] = octave + chord.root
                            + chord.quality.intervals[degree % count] + (degree >= count ? 12 : 0);
                }
                Arrays.sort(pitches);
                if (pitches[0] < 49 || pitches[count - 1] > 73) {
                    continue;
                }
                int cost = 2 * Math.abs(pitches[0] - 54) + Math.abs(pitches[count - 1] - 66);
                if (previous != null) {
                    for (int index = 0; index < count; index++) {
                        int reference = previous[Math.min(index, previous.length - 1)];
                        cost += 2 * Math.abs(pitches[index] - reference);
                    }
                }
                if (cost < bestCost) {
                    best = pitches;
                    bestCost = cost;
                }
            }
        }
        return best;
    }

    private static void stack(ArrayList<MusicProject.Note> notes, int tick, int length,
            int[] pitches, int velocity) {
        for (int pitch : pitches) {
            add(notes, tick, length, pitch, velocity);
        }
    }

    private static void add(ArrayList<MusicProject.Note> notes, int tick, int length,
            int pitch, int velocity) {
        notes.add(new MusicProject.Note(tick, length, pitch, velocity));
    }

    private static Chord chord(int root, Quality quality) {
        return new Chord(root, quality);
    }

    private static Chord major(int root) {
        return chord(root, Quality.MAJOR);
    }

    private static Chord minor(int root) {
        return chord(root, Quality.MINOR);
    }

    private Harmony() {}
}
