"""Build MIMIUP's compact acoustic bank from CC-licensed piano recordings."""
from array import array
import base64
from json import load
from pathlib import Path
import shutil
from struct import pack
import subprocess
import sys
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen


RATE = 22_050
ROOTS = range(21, 109, 6)
MAX_NOTE_SECONDS = 2.75
TARGET_PEAK = 10_000
SOURCE_REPOSITORY = "gleitz/midi-js-soundfonts"
SOURCE_REVISION = "044fab8e1456bfafc5776e86dfd6bb8697149aef"
SAMPLE_CACHE = Path(__file__).resolve().parent / "sample-cache"
TARGET = Path(__file__).resolve().parents[1] / "app/src/main/assets/piano.bin"
NOTE_NAMES = ("C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B")
TONES = (
    ("FluidR3_GM", 9400),
    ("MusyngKite", 6900),
    ("FatBoy", 8100),
)


def note_name(pitch):
    return f"{NOTE_NAMES[pitch % 12]}{pitch // 12 - 1}"


def download_sample(soundfont, pitch):
    name = note_name(pitch) + ".mp3"
    cache = SAMPLE_CACHE / soundfont
    cache.mkdir(parents=True, exist_ok=True)
    target = cache / name
    if target.is_file():
        return target

    resource = f"{soundfont}/acoustic_grand_piano-mp3/{name}"
    raw_url = f"https://raw.githubusercontent.com/{SOURCE_REPOSITORY}/{SOURCE_REVISION}/{resource}"
    api_url = (
        f"https://api.github.com/repos/{SOURCE_REPOSITORY}/contents/"
        f"{resource}?ref={SOURCE_REVISION}"
    )
    for url, raw in ((raw_url, True), (api_url, False)):
        request = Request(url, headers={"User-Agent": "MIMIUP-piano-bank"})
        if not raw:
            request.add_header("Accept", "application/vnd.github+json")
        try:
            with urlopen(request, timeout=20) as response:
                if raw:
                    sample = response.read()
                else:
                    sample = base64.b64decode(load(response)["content"])
            if len(sample) < 128 or not sample.startswith(b"ID3") and not sample.startswith(b"\xff\xfb"):
                raise ValueError(f"Invalid MP3 sample for {soundfont} {name}")
            target.write_bytes(sample)
            return target
        except (HTTPError, TimeoutError, URLError, ValueError):
            if url == api_url:
                raise RuntimeError(f"Could not download the {soundfont} piano sample {name}")

    raise RuntimeError(f"Could not download the {soundfont} piano sample {name}")


def render_sample(source, cutoff, ffmpeg):
    command = (
        ffmpeg,
        "-v", "error",
        "-i", str(source),
        "-vn",
        "-ac", "1",
        "-ar", str(RATE),
        "-t", str(MAX_NOTE_SECONDS),
        "-af", f"lowpass=f={cutoff}:poles=2,afade=t=out:st=2.53:d=0.20",
        "-f", "s16le",
        "-acodec", "pcm_s16le",
        "pipe:1",
    )
    result = subprocess.run(command, check=True, capture_output=True)
    if len(result.stdout) < RATE * 2:
        raise RuntimeError(f"Decoded piano sample is too short: {source.name}")
    pcm = array("h")
    pcm.frombytes(result.stdout)
    peak = max(abs(sample) for sample in pcm)
    gain = TARGET_PEAK / peak
    for index, sample in enumerate(pcm):
        pcm[index] = min(32767, max(-32768, round(sample * gain)))
    if sys.byteorder == "little":
        pcm.byteswap()
    return pcm


def main():
    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        raise RuntimeError("Install FFmpeg and add ffmpeg.exe to PATH to rebuild piano samples")

    TARGET.parent.mkdir(parents=True, exist_ok=True)
    temporary = TARGET.with_name("piano.bin.tmp")
    source_count = 0
    try:
        with temporary.open("wb") as output:
            output.write(pack(">III", 0x4D504941, len(TONES), len(ROOTS)))
            for soundfont, cutoff in TONES:
                for pitch in ROOTS:
                    sample_file = download_sample(soundfont, pitch)
                    pcm = render_sample(sample_file, cutoff, ffmpeg)
                    output.write(pack(">II", pitch, len(pcm)))
                    output.write(pcm.tobytes())
                    source_count += 1
        temporary.replace(TARGET)
    finally:
        if temporary.exists():
            temporary.unlink()

    print(f"{TARGET.name}: {TARGET.stat().st_size:,} bytes")
    print(f"Rendered {source_count} real piano samples from the pinned MIDI.js Soundfonts release.")


if __name__ == "__main__":
    main()
