#!/usr/bin/env python3
"""Measures the files exported on the emulator against the source clips."""
import math, re, subprocess, sys

ASSETS = "app/src/androidTest/assets/"
DEVICE = "e2e-out/device/"

def mean(path, start=None, end=None, freq=None):
    af = []
    if start is not None:
        af.append(f"atrim=start={start}:end={end}")
    if freq:
        af.append(f"bandpass=f={freq}:width_type=h:w=40")
    af.append("volumedetect")
    r = subprocess.run(["ffmpeg", "-nostdin", "-i", path, "-vn", "-af", ",".join(af), "-f", "null", "-"],
                       capture_output=True, text=True)
    m = re.search(r"mean_volume: (-?[\d.]+) dB", r.stderr)
    if not m:
        print(r.stderr[-1500:])
        raise SystemExit(f"no audio level measured for {path}")
    return float(m.group(1))

def probe(path):
    r = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "stream=codec_type,codec_name,width,height,duration",
                        "-of", "compact", path], capture_output=True, text=True)
    return r.stdout.strip().replace("\n", " | ")

db = lambda gain: 20 * math.log10(gain)
ok = True

def check(label, got, base, expected, tol=0.6):
    global ok
    delta = got - base
    good = abs(delta - expected) <= tol
    ok &= good
    print(f"{'PASS' if good else 'FAIL'}  {label:52s} measured {delta:+6.2f} dB   expected {expected:+6.2f} dB")

main = mean(ASSETS + "e2e_main.mp4", 0.5, 5.5)
second = mean(ASSETS + "e2e_second.mp4", 0.5, 5.5)
print(f"source levels: main {main} dB, second {second} dB")
for name in ["single_clip50.mp4", "single_overall150.mp4", "two_clips_clip2_200_split.mp4"]:
    print(f"{name}: {probe(DEVICE + name)}")

check("one clip at 50%", mean(DEVICE + "single_clip50.mp4", 0.5, 5.5), main, db(0.5))
check("one clip, overall 150%", mean(DEVICE + "single_overall150.mp4", 0.5, 5.5), main, db(1.5))
check("two clips: clip 1 untouched", mean(DEVICE + "two_clips_clip2_200_split.mp4", 0.5, 5.5), main, db(1.0))
check("two clips: clip 2 at 200%, before the split point", mean(DEVICE + "two_clips_clip2_200_split.mp4", 6.5, 8.5), second, db(2.0))
check("two clips: clip 2 at 200%, after the split point", mean(DEVICE + "two_clips_clip2_200_split.mp4", 9.5, 11.5), second, db(2.0))
for name in ["music_control.mp4", "music_clip50.mp4"]:
    print(f"{name}: {probe(DEVICE + name)}")
check("clip 50% under music: clip tone", mean(DEVICE + "music_clip50.mp4", 0.5, 5.5, 440), mean(DEVICE + "music_control.mp4", 0.5, 5.5, 440), db(0.5))
check("clip 50% under music: music tone untouched", mean(DEVICE + "music_clip50.mp4", 0.5, 5.5, 220), mean(DEVICE + "music_control.mp4", 0.5, 5.5, 220), db(1.0))
print("ALL PASS" if ok else "SOME FAILED")
sys.exit(0 if ok else 1)
