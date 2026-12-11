package com.mimiup.studio;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class Arrangement {
    static final class Event {
        final int tick;
        final int id;
        final int track;
        final int pitch;
        final int velocity;

        Event(int tick, int id, int track, int pitch, int velocity) {
            this.tick = tick;
            this.id = id;
            this.track = track;
            this.pitch = pitch;
            this.velocity = velocity;
        }
    }

    static final Comparator<Event> ORDER = Comparator.comparingInt((Event event) -> event.tick)
            .thenComparingInt(event -> event.velocity == 0 ? 0 : 1);

    static List<MusicProject.Note> notesFor(MusicProject project, int index) {
        MusicProject.Track track = project.tracks.get(index);
        if (track.muted) {
            return new ArrayList<>();
        }
        if (index == 0) {
            ArrayList<MusicProject.Note> notes = Harmony.accompaniment(project);
            notes.addAll(track.notes);
            return notes;
        }
        return track.notes;
    }

    static Event[] playback(MusicProject project, int fromTick) {
        ArrayList<Event> events = new ArrayList<>();
        int nextId = 1;
        for (int track = 0; track < project.tracks.size(); track++) {
            for (MusicProject.Note note : notesFor(project, track)) {
                if (note.end() <= fromTick) {
                    continue;
                }
                events.add(new Event(Math.max(note.start, fromTick), nextId, track,
                        note.pitch, note.velocity));
                events.add(new Event(note.end(), nextId, track, note.pitch, 0));
                nextId++;
            }
        }
        events.sort(ORDER);
        return events.toArray(new Event[0]);
    }

    private Arrangement() {}
}
