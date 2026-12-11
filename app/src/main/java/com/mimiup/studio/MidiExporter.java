package com.mimiup.studio;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class MidiExporter {
    static void write(MusicProject project, OutputStream target) throws IOException {
        DataOutputStream file = new DataOutputStream(target);
        file.writeBytes("MThd");
        file.writeInt(6);
        file.writeShort(1);
        file.writeShort(project.tracks.size() + 1);
        file.writeShort(MusicProject.PPQ);

        TrackChunk conductor = new TrackChunk();
        conductor.meta(0, 0x03, project.name.getBytes(StandardCharsets.UTF_8));
        conductor.meta(0, 0x58, new byte[]{4, 2, 24, 8});
        int tempo = Math.round(60_000_000f / project.bpm);
        conductor.meta(0, 0x51, new byte[]{(byte) (tempo >> 16), (byte) (tempo >> 8), (byte) tempo});
        conductor.finish(file, project.end());

        for (int channel = 0; channel < project.tracks.size(); channel++) {
            MusicProject.Track track = project.tracks.get(channel);
            TrackChunk chunk = new TrackChunk();
            chunk.meta(0, 0x03, track.name.getBytes(StandardCharsets.UTF_8));
            chunk.delta(0);
            chunk.bytes.write(0xc0 | channel);
            chunk.bytes.write(track.tone.midiProgram);
            for (Arrangement.Event event : midiEvents(Arrangement.notesFor(project, channel))) {
                chunk.delta(event.tick);
                chunk.bytes.write((event.velocity == 0 ? 0x80 : 0x90) | channel);
                chunk.bytes.write(event.pitch);
                chunk.bytes.write(event.velocity);
            }
            chunk.finish(file, project.end());
        }
        file.flush();
    }

    private static ArrayList<Arrangement.Event> midiEvents(List<MusicProject.Note> source) {
        ArrayList<MusicProject.Note> notes = new ArrayList<>(source);
        notes.sort(Comparator.comparingInt((MusicProject.Note note) -> note.pitch)
                .thenComparingInt(note -> note.start));
        ArrayList<Arrangement.Event> events = new ArrayList<>();
        MusicProject.Note current = null;
        for (MusicProject.Note note : notes) {
            if (current != null && current.pitch == note.pitch && current.start == note.start) {
                current = new MusicProject.Note(current.start, Math.max(current.length, note.length),
                        current.pitch, Math.max(current.velocity, note.velocity));
            } else {
                if (current != null) {
                    int end = current.pitch == note.pitch
                            ? Math.min(current.end(), note.start) : current.end();
                    add(events, current, end);
                }
                current = note;
            }
        }
        if (current != null) {
            add(events, current, current.end());
        }
        events.sort(Arrangement.ORDER);
        return events;
    }

    private static void add(ArrayList<Arrangement.Event> events, MusicProject.Note note, int end) {
        events.add(new Arrangement.Event(note.start, 0, 0, note.pitch, note.velocity));
        events.add(new Arrangement.Event(end, 0, 0, note.pitch, 0));
    }

    private static final class TrackChunk {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int tick;

        void delta(int at) {
            variable(at - tick);
            tick = at;
        }

        void meta(int at, int kind, byte[] data) throws IOException {
            delta(at);
            bytes.write(0xff);
            bytes.write(kind);
            variable(data.length);
            bytes.write(data);
        }

        void finish(DataOutputStream output, int end) throws IOException {
            meta(end, 0x2f, new byte[0]);
            output.writeBytes("MTrk");
            output.writeInt(bytes.size());
            bytes.writeTo(output);
        }

        void variable(int value) {
            int encoded = value & 0x7f;
            while ((value >>= 7) != 0) {
                encoded = (encoded << 8) | ((value & 0x7f) | 0x80);
            }
            while ((encoded & 0x80) != 0) {
                bytes.write(encoded & 0xff);
                encoded >>>= 8;
            }
            bytes.write(encoded);
        }
    }

    private MidiExporter() {}
}
