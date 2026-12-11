package com.mimiup.studio;

import android.content.res.AssetManager;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;

final class PianoBank {
    static final int RATE = 22050;
    static final int FRACTION_BITS = 12;
    static final int ONE = 1 << FRACTION_BITS;
    final Sample[][] map = new Sample[MusicProject.Tone.values().length][128];

    static final class Sample {
        final short[] pcm;
        final int stride;

        Sample(short[] pcm, int stride) {
            this.pcm = pcm;
            this.stride = stride;
        }
    }

    PianoBank(AssetManager assets) throws IOException {
        try (DataInputStream input = new DataInputStream(
                new BufferedInputStream(assets.open("piano.bin"), 32768))) {
            if (input.readInt() != 0x4d504941 || input.readInt() != map.length) {
                throw new IOException("钢琴音色文件格式无效");
            }
            int count = input.readInt();
            if (count != 14) {
                throw new IOException("钢琴音色文件不完整");
            }
            for (Sample[] tone : map) {
                int[] roots = new int[count];
                short[][] pcm = new short[count][];
                for (int index = 0; index < count; index++) {
                    roots[index] = input.readInt();
                    int length = input.readInt();
                    if (length < 2 || length > RATE * 3) {
                        throw new IOException("钢琴采样长度无效");
                    }
                    pcm[index] = new short[length];
                    byte[] encoded = new byte[length * 2];
                    input.readFully(encoded);
                    for (int frame = 0; frame < length; frame++) {
                        pcm[index][frame] = (short) ((encoded[frame * 2] << 8)
                                | (encoded[frame * 2 + 1] & 0xff));
                    }
                }
                int closest = 0;
                for (int pitch = 0; pitch < tone.length; pitch++) {
                    if (closest + 1 < count
                            && Math.abs(pitch - roots[closest + 1]) <= Math.abs(pitch - roots[closest])) {
                        closest++;
                    }
                    double ratio = Math.pow(2, (pitch - roots[closest]) / 12.0);
                    tone[pitch] = new Sample(pcm[closest], (int) Math.round(ONE * ratio));
                }
            }
        }
    }
}
