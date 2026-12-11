package com.mimiup.studio;

import android.content.res.AssetManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Process;

import java.io.IOException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

final class AudioEngine implements AutoCloseable {
    private static final int RATE = PianoBank.RATE;
    private static final int BLOCK = 256;
    private static final int MAX_VOICES = 24;
    private static final int RELEASE_STEP = 3;
    private static final long NO_FRAME = Long.MAX_VALUE;

    private final AssetManager assets;
    private final Consumer<String> errors;
    private final LinkedBlockingQueue<Runnable> commands = new LinkedBlockingQueue<>();
    private final AtomicInteger keys = new AtomicInteger();
    private final Thread worker;
    private final Voice[] voices = new Voice[MAX_VOICES];
    private final short[] buffer = new short[BLOCK];
    private final short[] click = makeClick(1100);
    private final short[] downbeat = makeClick(1570);
    private volatile boolean closing;
    private volatile boolean failed;

    // The audio thread owns the bank, transport, and voice pool.
    private PianoBank bank;
    private AudioTrack output;
    private boolean streaming;
    private long writtenFrames;
    private int voiceCount;
    private long order;
    private short[] currentClick = click;
    private int clickIndex = click.length;
    private int silentBlocks;
    private boolean metronome;
    private Run run;

    static final class Playback {
        final int from;
        final int end;
        final double framesPerTick;
        volatile int position;
        volatile boolean finished;

        Playback(int from, int end, int bpm) {
            this.from = from;
            this.end = end;
            position = from;
            framesPerTick = RATE * 60.0 / (bpm * MusicProject.PPQ);
        }

        long frameOffset(int tick) {
            return Math.round((tick - from) * framesPerTick);
        }
    }

    AudioEngine(AssetManager assets, Consumer<String> errors) {
        this.assets = assets;
        this.errors = errors;
        for (int index = 0; index < voices.length; index++) {
            voices[index] = new Voice();
        }
        worker = new Thread(this::work, "MIMIUP Audio");
        worker.start();
    }

    Playback play(MusicProject snapshot, int from) {
        Playback playback = new Playback(from, snapshot.end(), snapshot.bpm);
        if (failed || closing) {
            playback.finished = true;
        } else {
            commands.offer(() -> {
                stopRun();
                metronome = snapshot.metronome;
                run = new Run(snapshot, playback, writtenFrames);
            });
        }
        return playback;
    }

    void stop(Playback playback) {
        send(() -> {
            if (run != null && run.playback == playback) {
                stopRun();
            }
        });
    }

    void setMetronome(boolean enabled) {
        send(() -> metronome = enabled);
    }

    int keyOn(int pitch, MusicProject.Tone tone, int velocity) {
        int id = keys.decrementAndGet();
        send(() -> startVoice(id, pitch, tone, velocity, NO_FRAME));
        return id;
    }

    void keyOff(int id) {
        send(() -> release(id));
    }

    void preview(int[] pitches, MusicProject.Tone tone) {
        send(() -> {
            long end = writtenFrames + RATE / 3;
            for (int pitch : pitches) {
                startVoice(keys.decrementAndGet(), pitch, tone, 80, end);
            }
        });
    }

    void silence() {
        send(() -> {
            if (run != null) {
                run.playback.finished = true;
                run = null;
            }
            voiceCount = 0;
            clickIndex = click.length;
            pauseOutput();
        });
    }

    @Override
    public void close() {
        closing = true;
        worker.interrupt();
    }

    private void send(Runnable command) {
        if (!failed && !closing) {
            commands.offer(command);
        }
    }

    private void work() {
        try {
            bank = new PianoBank(assets);
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
            while (!closing) {
                Runnable command = streaming ? commands.poll() : commands.take();
                while (command != null) {
                    command.run();
                    command = commands.poll();
                }
                boolean active = run != null || voiceCount != 0 || clickIndex < click.length;
                if (!active && (!streaming || ++silentBlocks > 12)) {
                    pauseOutput();
                    continue;
                }
                if (active) {
                    silentBlocks = 0;
                }
                startOutput();
                render();
                write();
                updatePosition();
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException error) {
            failed = true;
            android.util.Log.e("MIMIUP", "Audio engine failed", error);
            if (!closing) {
                errors.accept("钢琴音频无法启动，请重新打开应用");
            }
        } finally {
            if (run != null) {
                run.playback.finished = true;
            }
            commands.clear();
            if (output != null) {
                output.release();
            }
        }
    }

    private void startOutput() throws IOException {
        if (output == null) {
            int minimum = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (minimum <= 0) {
                throw new IOException("Invalid audio buffer size: " + minimum);
            }
            output = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(Math.max(minimum, BLOCK * 6))
                    .build();
            if (output.getState() != AudioTrack.STATE_INITIALIZED) {
                throw new IOException("AudioTrack failed to initialize");
            }
        }
        if (!streaming) {
            output.play();
            streaming = true;
        }
    }

    private void pauseOutput() {
        if (streaming) {
            output.pause();
            output.flush();
            streaming = false;
            writtenFrames = 0;
            silentBlocks = 0;
        }
    }

    private void write() throws IOException {
        int offset = 0;
        while (offset < buffer.length) {
            int count = output.write(buffer, offset, buffer.length - offset, AudioTrack.WRITE_BLOCKING);
            if (count <= 0) {
                throw new IOException("AudioTrack write returned " + count);
            }
            offset += count;
        }
        writtenFrames += BLOCK;
    }

    private void updatePosition() {
        if (run == null) {
            return;
        }
        long played = output.getPlaybackHeadPosition() & 0xffffffffL;
        if (played >= run.endFrame) {
            run.playback.position = run.playback.end;
            stopRun();
        } else if (played >= run.startFrame) {
            run.playback.position = run.playback.from
                    + (int) ((played - run.startFrame) / run.playback.framesPerTick);
        }
    }

    private void stopRun() {
        if (run == null) {
            return;
        }
        run.playback.finished = true;
        run = null;
        clickIndex = click.length;
        for (int index = 0; index < voiceCount; index++) {
            if (voices[index].id > 0) {
                voices[index].id = 0;
                voices[index].releasing = true;
            }
        }
    }

    private void render() {
        for (int index = 0; index < BLOCK; index++) {
            long frame = writtenFrames + index;
            if (run != null && frame >= run.nextEventFrame) {
                run.fire(frame);
            }
            if (run != null && frame >= run.nextBeatFrame) {
                if (metronome) {
                    currentClick = run.beat % 4 == 0 ? downbeat : click;
                    clickIndex = 0;
                }
                run.nextBeat();
            }
            int sum = clickIndex < currentClick.length ? currentClick[clickIndex++] : 0;
            for (int active = 0; active < voiceCount;) {
                Voice voice = voices[active];
                voice.releasing |= frame >= voice.liveEnd;
                int sampleIndex = voice.position >>> PianoBank.FRACTION_BITS;
                if (sampleIndex >= voice.pcm.length - 1 || voice.envelope <= 0) {
                    voices[active] = voices[--voiceCount];
                    voices[voiceCount] = voice;
                    continue;
                }
                int first = voice.pcm[sampleIndex];
                int fraction = voice.position & (PianoBank.ONE - 1);
                int sample = first + ((voice.pcm[sampleIndex + 1] - first) * fraction
                        >> PianoBank.FRACTION_BITS);
                int gain = voice.gain;
                if (voice.releasing) {
                    gain = gain * voice.envelope >> PianoBank.FRACTION_BITS;
                    voice.envelope -= RELEASE_STEP;
                }
                sum += sample * gain >> PianoBank.FRACTION_BITS;
                voice.position += voice.stride;
                active++;
            }
            int magnitude = Math.abs(sum);
            if (magnitude > 24576) {
                int excess = magnitude - 24576;
                magnitude = 24576 + excess * 8191 / (excess + 8192);
                sum = sum < 0 ? -magnitude : magnitude;
            }
            buffer[index] = (short) sum;
        }
    }

    private void startVoice(int id, int pitch, MusicProject.Tone tone, int velocity, long liveEnd) {
        Voice voice;
        if (voiceCount < voices.length) {
            voice = voices[voiceCount++];
        } else {
            voice = voices[0];
            for (int index = 1; index < voiceCount; index++) {
                Voice candidate = voices[index];
                if (candidate.priority() < voice.priority()
                        || (candidate.priority() == voice.priority() && candidate.order < voice.order)) {
                    voice = candidate;
                }
            }
        }
        PianoBank.Sample sample = bank.map[tone.ordinal()][pitch];
        voice.id = id;
        voice.pcm = sample.pcm;
        voice.stride = sample.stride;
        voice.position = 0;
        voice.gain = 256 + (velocity * velocity * 2650) / (127 * 127);
        voice.envelope = PianoBank.ONE;
        voice.releasing = false;
        voice.order = order++;
        voice.liveEnd = liveEnd;
    }

    private void release(int id) {
        for (int index = 0; index < voiceCount; index++) {
            if (voices[index].id == id) {
                voices[index].releasing = true;
                break;
            }
        }
    }

    private static short[] makeClick(int frequency) {
        short[] result = new short[RATE / 32];
        for (int index = 0; index < result.length; index++) {
            double taper = 1 - (double) index / result.length;
            result[index] = (short) (2800 * taper * taper
                    * Math.sin(2 * Math.PI * frequency * index / RATE));
        }
        return result;
    }

    private static final class Voice {
        int id;
        short[] pcm;
        int position;
        int stride;
        int gain;
        int envelope;
        long liveEnd;
        long order;
        boolean releasing;

        int priority() {
            return releasing ? 0 : (id > 0 ? 1 : 2);
        }
    }

    private final class Run {
        final Playback playback;
        final Arrangement.Event[] events;
        final MusicProject.Tone[] tones;
        final long startFrame;
        final long endFrame;
        int index;
        int beat;
        long nextEventFrame;
        long nextBeatFrame;

        Run(MusicProject project, Playback playback, long startFrame) {
            this.playback = playback;
            this.startFrame = startFrame;
            endFrame = startFrame + playback.frameOffset(playback.end);
            events = Arrangement.playback(project, playback.from);
            tones = new MusicProject.Tone[project.tracks.size()];
            for (int track = 0; track < tones.length; track++) {
                tones[track] = project.tracks.get(track).tone;
            }
            nextEvent();
            beat = (playback.from + MusicProject.PPQ - 1) / MusicProject.PPQ - 1;
            nextBeat();
        }

        void fire(long frame) {
            while (frame >= nextEventFrame) {
                Arrangement.Event event = events[index++];
                if (event.velocity == 0) {
                    release(event.id);
                } else {
                    startVoice(event.id, event.pitch, tones[event.track], event.velocity, NO_FRAME);
                }
                nextEvent();
            }
        }

        void nextEvent() {
            nextEventFrame = index < events.length
                    ? startFrame + playback.frameOffset(events[index].tick) : NO_FRAME;
        }

        void nextBeat() {
            int tick = ++beat * MusicProject.PPQ;
            nextBeatFrame = tick < playback.end ? startFrame + playback.frameOffset(tick) : NO_FRAME;
        }
    }
}
