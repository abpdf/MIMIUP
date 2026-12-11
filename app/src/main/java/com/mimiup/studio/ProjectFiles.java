package com.mimiup.studio;

import android.content.Context;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.UUID;

final class ProjectFiles {
    private static final int VERSION = 1;
    private static final int MAX_FILE_SIZE = 2 * 1024 * 1024;
    private final AtomicFile active;
    private final File library;

    ProjectFiles(Context context) {
        File storage = context.getFilesDir();
        active = new AtomicFile(new File(storage, "active-project"));
        library = new File(storage, "projects");
    }

    boolean hasAutosave() {
        File file = active.getBaseFile();
        return file.exists() || new File(file.getPath() + ".bak").exists();
    }

    MusicProject recover() throws IOException, JSONException {
        String id;
        try {
            id = UUID.fromString(new String(active.readFully(), StandardCharsets.US_ASCII)).toString();
        } catch (IllegalArgumentException invalid) {
            throw new IOException("无法识别上次打开的工程", invalid);
        }
        return load(new Entry(new File(library, id + ".mimiup"), ""));
    }

    void autosave(MusicProject project) throws IOException, JSONException {
        saveToLibrary(project);
        FileOutputStream output = active.startWrite();
        try {
            output.write(project.id.getBytes(StandardCharsets.US_ASCII));
            active.finishWrite(output);
        } catch (IOException | RuntimeException error) {
            active.failWrite(output);
            throw error;
        }
    }

    void saveToLibrary(MusicProject project) throws IOException, JSONException {
        if (!library.isDirectory() && !library.mkdirs()) {
            throw new IOException("无法创建工程目录");
        }
        writeAtomically(new AtomicFile(new File(library, project.id + ".mimiup")), project);
    }

    static final class Entry {
        final File file;
        final String name;

        Entry(File file, String name) {
            this.file = file;
            this.name = name;
        }
    }

    ArrayList<Entry> list() {
        ArrayList<Entry> entries = new ArrayList<>();
        File[] files = library.listFiles((directory, name) -> name.endsWith(".mimiup"));
        if (files != null) {
            java.util.Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
            for (File file : files) {
                try (InputStream input = new AtomicFile(file).openRead()) {
                    entries.add(new Entry(file, readJson(input).getString("name")));
                } catch (IOException | JSONException invalid) {
                    entries.add(new Entry(file, file.getName()));
                }
            }
        }
        return entries;
    }

    MusicProject load(Entry entry) throws IOException, JSONException {
        try (InputStream input = new AtomicFile(entry.file).openRead()) {
            return decode(input);
        }
    }

    static void encode(MusicProject project, OutputStream output) throws IOException, JSONException {
        JSONObject root = new JSONObject();
        root.put("format", "MIMIUP");
        root.put("version", VERSION);
        root.put("id", project.id);
        root.put("name", project.name);
        root.put("bpm", project.bpm);
        root.put("metronome", project.metronome);
        root.put("pattern", project.pattern.name());
        JSONArray chords = new JSONArray();
        for (Harmony.Chord chord : project.chords) {
            if (chord == null) {
                chords.put(JSONObject.NULL);
            } else {
                chords.put(new JSONArray().put(chord.root).put(chord.quality.name()));
            }
        }
        root.put("chords", chords);
        JSONArray tracks = new JSONArray();
        for (MusicProject.Track track : project.tracks) {
            JSONArray notes = new JSONArray();
            for (MusicProject.Note note : track.notes) {
                notes.put(new JSONArray().put(note.start).put(note.length)
                        .put(note.pitch).put(note.velocity));
            }
            tracks.put(new JSONObject().put("name", track.name).put("tone", track.tone.name())
                    .put("muted", track.muted).put("notes", notes));
        }
        root.put("tracks", tracks);
        output.write(root.toString().getBytes(StandardCharsets.UTF_8));
    }

    static MusicProject decode(InputStream input) throws IOException, JSONException {
        JSONObject root = readJson(input);
        if (!"MIMIUP".equals(root.optString("format")) || root.optInt("version") != VERSION) {
            throw new IOException("无法识别此工程文件的格式或版本");
        }
        try {
            String id = UUID.fromString(root.getString("id")).toString();
            MusicProject project = new MusicProject(id, name(root.getString("name")));
            project.bpm = bounded(root.getInt("bpm"), MusicProject.MIN_BPM, MusicProject.MAX_BPM);
            project.metronome = root.optBoolean("metronome");
            project.pattern = Harmony.Pattern.valueOf(root.getString("pattern"));
            JSONArray chords = root.getJSONArray("chords");
            int bars = bounded(chords.length(), 1, MusicProject.MAX_BARS);
            project.chords = new Harmony.Chord[bars];
            for (int bar = 0; bar < bars; bar++) {
                if (!chords.isNull(bar)) {
                    JSONArray chord = chords.getJSONArray(bar);
                    project.chords[bar] = new Harmony.Chord(bounded(chord.getInt(0), 0, 11),
                            Harmony.Quality.valueOf(chord.getString(1)));
                }
            }
            JSONArray tracks = root.getJSONArray("tracks");
            int count = bounded(tracks.length(), 1, MusicProject.MAX_TRACKS);
            for (int index = 0; index < count; index++) {
                JSONObject source = tracks.getJSONObject(index);
                MusicProject.Track track = new MusicProject.Track(name(source.getString("name")),
                        MusicProject.Tone.valueOf(source.getString("tone")));
                track.muted = source.optBoolean("muted");
                JSONArray notes = source.getJSONArray("notes");
                bounded(notes.length(), 0, MusicProject.MAX_NOTES);
                for (int n = 0; n < notes.length(); n++) {
                    JSONArray note = notes.getJSONArray(n);
                    int start = bounded(note.getInt(0), 0, project.end() - 1);
                    int length = bounded(note.getInt(1), 1, project.end() - start);
                    int pitch = bounded(note.getInt(2), 21, 108);
                    int velocity = bounded(note.getInt(3), 1, 127);
                    track.notes.add(new MusicProject.Note(start, length, pitch, velocity));
                }
                project.tracks.add(track);
            }
            return project;
        } catch (IllegalArgumentException invalid) {
            throw new IOException("工程中有无效的音符或设置", invalid);
        }
    }

    private static JSONObject readJson(InputStream input) throws IOException, JSONException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (bytes.size() + count > MAX_FILE_SIZE) {
                throw new IOException("工程文件过大");
            }
            bytes.write(buffer, 0, count);
        }
        return new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
    }

    private static String name(String input) {
        String name = input.trim();
        if (name.isEmpty() || name.length() > 48) {
            throw new IllegalArgumentException();
        }
        return name;
    }

    private static int bounded(int value, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException();
        }
        return value;
    }

    private static void writeAtomically(AtomicFile file, MusicProject project)
            throws IOException, JSONException {
        FileOutputStream output = file.startWrite();
        try {
            encode(project, output);
            file.finishWrite(output);
        } catch (IOException | JSONException | RuntimeException error) {
            file.failWrite(output);
            throw error;
        }
    }
}
