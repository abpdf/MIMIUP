"""Render MIMIUP's original, deterministic piano bank using the standard library."""
from array import array
from math import exp, pi, sin
from pathlib import Path
from random import Random
from struct import pack
import sys


RATE = 22_050
ROOTS = range(27, 106, 6)
# Relative partials, decay scale, hammer level, and inharmonicity.
TONES = (
    ((1.0, .49, .28, .14, .12, .062, .038, .026, .012), 1.00, .042, .00027),
    ((1.0, .31, .14, .082, .048, .025, .012, .009), .84, .024, .00022),
    ((1.0, .64, .38, .24, .15, .100, .057, .039, .029, .017), .91, .063, .00039),
)


def render(root, tone, seed):
    partials, decay_scale, hammer, stiffness = tone
    random = Random(seed)
    frequency = 440 * 2 ** ((root - 69) / 12)
    register = (root - ROOTS.start) / (ROOTS[-1] - ROOTS.start)
    length = int(RATE * (2.35 - .85 * register))
    sound = [0.0] * length
    for harmonic, level in enumerate(partials, 1):
        hz = frequency * harmonic * (1 + stiffness * harmonic * harmonic) ** .5
        if hz > .43 * RATE:
            break
        phase = random.random() * 2 * pi
        omega = 2 * pi * hz / RATE
        decay = (.94 - .51 * register) * decay_scale / harmonic ** .48
        damping = exp(-1 / (decay * RATE))
        detune = 1 + (0.00066 + .00039 * register) * (1 if harmonic % 2 else -1)
        amplitude = level / (1 + .29 * (harmonic - 1) * register)
        for index in range(length):
            attack = .72 * sin(index * omega + phase)
            string = .28 * sin(index * omega * detune + phase + .62)
            sound[index] += amplitude * (attack + string)
            amplitude *= damping

    delay_a, delay_b = int(.022 * RATE), int(.036 * RATE)
    attack_samples = int((.006 if seed // 128 == 1 else .0035) * RATE)
    hammer_damping = exp(-1 / (.0065 * RATE))
    previous_noise = 0.0
    pcm = array("h")
    for index, value in enumerate(sound):
        noise = random.uniform(-1, 1)
        near = .042 * sound[index - delay_a] if index >= delay_a else 0
        far = .028 * sound[index - delay_b] if index >= delay_b else 0
        tone_value = value + near + far + hammer * (noise - .48 * previous_noise)
        attack = min(1.0, index / attack_samples)
        tail = min(1.0, (length - 1 - index) / (.15 * RATE))
        gain = 10100 / (1 + .32 * sum(partials[1:]))
        pcm.append(max(-30000, min(30000, round(gain * attack * tail * tone_value))))
        hammer *= hammer_damping
        previous_noise = noise
    if sys.byteorder == "little":
        pcm.byteswap()
    return pcm


def main():
    target = Path(__file__).resolve().parents[1] / "app/src/main/assets/piano.bin"
    with target.open("wb") as output:
        output.write(pack(">III", 0x4D504941, len(TONES), len(ROOTS)))
        for index, tone in enumerate(TONES):
            for root in ROOTS:
                pcm = render(root, tone, index * 128 + root)
                output.write(pack(">II", root, len(pcm)))
                output.write(pcm.tobytes())
    print(f"{target.name}: {target.stat().st_size:,} bytes")


if __name__ == "__main__":
    main()
