#!/usr/bin/env python3
"""MP3 frame walker: prove the file is real MPEG-1 Layer III, not a renamed container.

Usage: python mp3check.py <file.mp3>
"""
import sys
import io

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

BITRATES = {
    1: {1: [0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448],
        2: [0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384],
        3: [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320]},
}
BITRATE_V1L3 = [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0]
SAMPLERATES = {3: [44100, 48000, 32000, 0]}   # version bits 3 == MPEG-1


def id3_len(data):
    if len(data) < 10 or data[:3] != b"ID3":
        return 0
    size = (data[6] & 0x7F) << 21 | (data[7] & 0x7F) << 14 | (data[8] & 0x7F) << 7 | (data[9] & 0x7F)
    return 10 + size


def main(path):
    data = open(path, "rb").read()
    total = len(data)
    pos = id3_len(data)
    frames = 0
    covered = 0
    rates = {}
    brs = {}
    chans = {}
    bad = 0
    first = pos

    while pos + 4 <= total:
        b0, b1, b2, b3 = data[pos], data[pos + 1], data[pos + 2], data[pos + 3]
        if b0 != 0xFF or (b1 & 0xE0) != 0xE0:
            bad += 1
            pos += 1
            if bad > 4096:
                break
            continue
        ver = (b1 >> 3) & 0x3          # 3 = MPEG-1
        layer = (b1 >> 1) & 0x3        # 1 = Layer III
        br_idx = (b2 >> 4) & 0xF
        sr_idx = (b2 >> 2) & 0x3
        pad = (b2 >> 1) & 0x1
        mode = (b3 >> 6) & 0x3
        if ver != 3 or layer != 1 or br_idx == 0 or br_idx == 15 or sr_idx == 3:
            pos += 1
            bad += 1
            if bad > 4096:
                break
            continue
        sr = SAMPLERATES[ver][sr_idx]
        br = BITRATE_V1L3[br_idx]
        flen = 144 * br * 1000 // sr + pad
        if flen <= 4 or pos + flen > total:
            break
        frames += 1
        covered += flen
        rates[sr] = rates.get(sr, 0) + 1
        brs[br] = brs.get(br, 0) + 1
        chans["stereo" if mode == 3 else ("joint" if mode == 1 else "dual/mono")] = \
            chans.get("stereo" if mode == 3 else ("joint" if mode == 1 else "dual/mono"), 0) + 1
        bad = 0
        pos += flen

    span = pos - first
    cover = (covered / span * 100.0) if span > 0 else 0.0
    ok = frames >= 20 and cover >= 50.0
    dur = sum(1152.0 / r for r, n in rates.items() for _ in range(n)) if rates else 0
    print("file            %s" % path)
    print("bytes           %d" % total)
    print("id3v2 bytes     %d" % first)
    print("frames          %d" % frames)
    print("coverage        %.1f%% of %d bytes" % (cover, span))
    print("sample rates    %s" % {k: v for k, v in rates.items()})
    print("bitrates kbps   %s" % {k: v for k, v in brs.items()})
    print("channels        %s" % chans)
    print("duration        %.2f s" % dur)
    print("VERDICT         %s" % ("VALID MPEG-1 Layer III" if ok else "NOT A VALID MP3"))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
