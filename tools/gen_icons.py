#!/usr/bin/env python3
"""Light Wars AR — launcher icon generator.

Pure stdlib PNG writer (zlib + struct), so icons can be regenerated on any machine without
an image toolchain. Draws the crosshair/beam emblem at every density bucket.
"""
import os
import struct
import zlib

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "res")
DENSITIES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}


def write_png(path, width, height, pixels):
    raw = bytearray()
    for y in range(height):
        raw.append(0)
        raw.extend(pixels[y * width * 4:(y + 1) * width * 4])

    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    png = b"\x89PNG\r\n\x1a\n"
    png += chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0))
    png += chunk(b"IDAT", zlib.compress(bytes(raw), 9))
    png += chunk(b"IEND", b"")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(png)


def render(size, round_icon=False):
    px = [[(0, 0, 0, 0) for _ in range(size)] for _ in range(size)]
    c = (size - 1) / 2.0

    def put(x, y, r, g, b, a=255):
        if 0 <= x < size and 0 <= y < size:
            px[y][x] = (r, g, b, a)

    def blend(x, y, r, g, b, a):
        if 0 <= x < size and 0 <= y < size:
            sr, sg, sb, sa = px[y][x]
            na = a / 255.0
            px[y][x] = (int(r * na + sr * (1 - na)), int(g * na + sg * (1 - na)), int(b * na + sb * (1 - na)), min(255, sa + int(a * (1 - sa / 255.0))))

    for y in range(size):
        for x in range(size):
            dx, dy = x - c, y - c
            dist = (dx * dx + dy * dy) ** 0.5
            edge = size / 2.0
            if round_icon:
                if dist > edge - 0.5:
                    continue
            else:
                corner = max(abs(dx), abs(dy))
                if corner > edge - 0.5:
                    continue
            # deep space gradient background
            t = y / float(size)
            r = int(4 + 10 * t)
            g = int(8 + 18 * t)
            b = int(18 + 30 * t)
            put(x, y, r, g, b)

    # arena rings
    for ring, alpha in ((0.34, 130), (0.24, 90)):
        rad = size * ring
        for ang in range(0, 3600):
            a = ang / 3600.0 * 6.283185307
            x = int(c + rad * __import__("math").cos(a))
            y = int(c + rad * __import__("math").sin(a))
            blend(x, y, 34, 211, 238, alpha)

    # diagonal beam: cyan -> magenta
    for i in range(int(size * 1.4)):
        x = int(size * 0.16 + i)
        y = int(size * 0.84 - i)
        for w in range(-max(1, size // 48), max(1, size // 48) + 1):
            blend(x + w, y + w, 255, 61, 154, 150)

    # crosshair
    arm = int(size * 0.30)
    gap = int(size * 0.07)
    thick = max(1, size // 28)
    for d in range(gap, gap + arm):
        for w in range(-thick, thick + 1):
            blend(int(c) + d, int(c) + w, 230, 245, 255, 255)
            blend(int(c) - d, int(c) + w, 230, 245, 255, 255)
            blend(int(c) + w, int(c) + d, 230, 245, 255, 255)
            blend(int(c) + w, int(c) - d, 230, 245, 255, 255)
    # center dot
    for yy in range(-thick, thick + 1):
        for xx in range(-thick, thick + 1):
            blend(int(c) + xx, int(c) + yy, 34, 211, 238, 255)

    flat = bytearray()
    for row in px:
        for (r, g, b, a) in row:
            flat.extend((r, g, b, a))
    return bytes(flat)


def main():
    for bucket, size in DENSITIES.items():
        out_dir = os.path.join(ROOT, "mipmap-" + bucket)
        write_png(os.path.join(out_dir, "ic_launcher.png"), size, size, render(size, False))
        write_png(os.path.join(out_dir, "ic_launcher_round.png"), size, size, render(size, True))
        print("wrote", bucket, size)


if __name__ == "__main__":
    main()
