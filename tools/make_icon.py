#!/usr/bin/env python3
"""Generate the launcher icon and notification icon (pure Python, no PIL).

Artwork: a mint gift box on a dark rounded tile, matching the app's palette.
The notification icon is a white silhouette on a transparent background, which
is what Android expects for status-bar icons.
"""
import math
import os
import struct
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, "..", "res")

TILE = (14, 18, 24, 255)
MINT = (141, 240, 180, 255)
MINT_DARK = (46, 148, 100, 255)

LAUNCHER_SIZES = {
    "mipmap-mdpi": 48,
    "mipmap-hdpi": 72,
    "mipmap-xhdpi": 96,
    "mipmap-xxhdpi": 144,
    "mipmap-xxxhdpi": 192,
}

STAT_SIZES = {
    "drawable-mdpi": 24,
    "drawable-hdpi": 36,
    "drawable-xhdpi": 48,
    "drawable-xxhdpi": 72,
    "drawable-xxxhdpi": 96,
}

SS = 4  # supersampling


def rounded_rect(x, y, x0, y0, x1, y1, r):
    if x < x0 or x > x1 or y < y0 or y > y1:
        return False
    cx = min(max(x, x0 + r), x1 - r)
    cy = min(max(y, y0 + r), y1 - r)
    return (x - cx) ** 2 + (y - cy) ** 2 <= r * r


def rotated_ellipse(x, y, cx, cy, rx, ry, angle):
    dx = x - cx
    dy = y - cy
    ca = math.cos(-angle)
    sa = math.sin(-angle)
    u = dx * ca - dy * sa
    v = dx * sa + dy * ca
    return (u / rx) ** 2 + (v / ry) ** 2 <= 1.0


def gift(x, y, mint, dark):
    """Return a color for a point in the gift artwork, or None."""
    color = None
    # Box.
    if rounded_rect(x, y, 0.232, 0.468, 0.768, 0.808, 0.038):
        color = mint
    # Lid.
    if rounded_rect(x, y, 0.192, 0.382, 0.808, 0.506, 0.034):
        color = mint
    # Bow leaves.
    if rotated_ellipse(x, y, 0.402, 0.338, 0.108, 0.050, math.radians(-24)):
        color = mint
    if rotated_ellipse(x, y, 0.598, 0.338, 0.108, 0.050, math.radians(24)):
        color = mint
    # Ribbon crosses the lid and box.
    if rounded_rect(x, y, 0.462, 0.382, 0.538, 0.808, 0.014):
        color = dark
    # Knot.
    if (x - 0.5) ** 2 + (y - 0.368) ** 2 <= 0.034 ** 2:
        color = dark
    return color


def launcher_sample(x, y):
    """x, y are pixel coordinates in [0, size)."""
    s = launcher_sample.size
    nx = x / s
    ny = y / s
    if not rounded_rect(nx, ny, 0.03, 0.03, 0.97, 0.97, 0.225):
        return (0, 0, 0, 0)
    c = gift(nx, ny, MINT, MINT_DARK)
    return c if c else TILE


def statue_sample(x, y):
    s = statue_sample.size
    nx = x / s
    ny = y / s
    # A little inset so the silhouette is not clipped by the status bar mask.
    c = gift(nx, ny, (255, 255, 255, 255), (255, 255, 255, 255))
    return c if c else (0, 0, 0, 0)


def render(size, sampler, background):
    sampler.size = size
    rows = []
    for py in range(size):
        row = bytearray([0])  # PNG filter: none
        for px in range(size):
            r = g = b = a = 0
            for sy in range(SS):
                for sx in range(SS):
                    color = sampler(px + (sx + 0.5) / SS, py + (sy + 0.5) / SS)
                    if color is None:
                        color = background
                    r += color[0]
                    g += color[1]
                    b += color[2]
                    a += color[3]
            n = SS * SS
            row += bytes((r // n, g // n, b // n, a // n))
        rows.append(bytes(row))
    return png_bytes(size, b"".join(rows))


def png_bytes(size, raw):
    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    return (b"\x89PNG\r\n\x1a\n"
            + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw, 9))
            + chunk(b"IEND", b""))


def write(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(data)
    print("wrote", os.path.relpath(path, RES), len(data), "bytes")


def main():
    for folder, size in LAUNCHER_SIZES.items():
        write(os.path.join(RES, folder, "ic_launcher.png"), render(size, launcher_sample, TILE))
    for folder, size in STAT_SIZES.items():
        write(os.path.join(RES, folder, "ic_stat_claim.png"), render(size, statue_sample, (0, 0, 0, 0)))


if __name__ == "__main__":
    main()
