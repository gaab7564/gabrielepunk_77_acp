#!/usr/bin/env python3
"""Makes the status bar icon of the notifications (res/drawable-*dpi/ic_notify.png) from the app's logo
(res/drawable-nodpi/server_icon.png): Android draws that icon in one color from its alpha channel only, so the
logo's yellow and blue letters become a white shape on a transparent background, cropped to the letters and
centered in a square. Plain Python (zlib), no image library needed. Run it again if the logo changes:
    python3 tools/notify_icon.py
"""
import struct
import zlib
from pathlib import Path

PROJECT = Path(__file__).resolve().parent.parent
SOURCE = PROJECT / "res/drawable-nodpi/server_icon.png"
SIZES = {"mdpi": 24, "hdpi": 36, "xhdpi": 48, "xxhdpi": 72, "xxxhdpi": 96}  # 24 dp at each density
PADDING = 1 / 24      # free border of the 24 dp icon (Android asks for 1 dp)
BACKGROUND = 40       # brightness of the logo's near-black background and below: transparent
FULL = 140            # brightness from which a pixel is fully opaque


def read_png(path):
    """(width, height, rows of (r, g, b)) of an 8-bit RGB or RGBA, non-interlaced PNG."""
    data = path.read_bytes()
    assert data[:8] == b"\x89PNG\r\n\x1a\n", "not a PNG"
    pos, idat, header = 8, b"", None
    while pos < len(data):
        length, kind = struct.unpack(">I4s", data[pos:pos + 8])
        body = data[pos + 8:pos + 8 + length]
        if kind == b"IHDR":
            header = struct.unpack(">IIBBBBB", body)
        elif kind == b"IDAT":
            idat += body
        pos += 12 + length
    width, height, depth, color, _, _, interlace = header
    assert depth == 8 and color in (2, 6) and interlace == 0, "unsupported PNG"
    channels = 3 if color == 2 else 4
    raw, stride, rows, prev = zlib.decompress(idat), width * channels, [], bytearray(width * channels)
    for y in range(height):
        start = y * (stride + 1)
        kind, line = raw[start], bytearray(raw[start + 1:start + 1 + stride])
        for i in range(stride):
            a = line[i - channels] if i >= channels else 0
            b = prev[i]
            c = prev[i - channels] if i >= channels else 0
            if kind == 1:
                line[i] = (line[i] + a) & 255
            elif kind == 2:
                line[i] = (line[i] + b) & 255
            elif kind == 3:
                line[i] = (line[i] + (a + b) // 2) & 255
            elif kind == 4:
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                line[i] = (line[i] + (a if pa <= pb and pa <= pc else b if pb <= pc else c)) & 255
        rows.append([tuple(line[x * channels:x * channels + 3]) for x in range(width)])
        prev = line
    return width, height, rows


def write_png(path, size, alpha):
    """A white size x size RGBA PNG whose alpha is alpha[y][x] (0..255)."""
    raw = b"".join(b"\x00" + b"".join(bytes((255, 255, 255, a)) for a in row) for row in alpha)

    def chunk(kind, body):
        return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body) & 0xFFFFFFFF)

    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0)) \
        + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b"")
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(".part")
    tmp.write_bytes(png)
    tmp.replace(path)


def main():
    width, height, rows = read_png(SOURCE)
    # How opaque each pixel of the logo is: its brightest color channel, from BACKGROUND (0) to FULL (255).
    mask = [[max(0, min(255, (max(p) - BACKGROUND) * 255 // (FULL - BACKGROUND))) for p in row] for row in rows]
    ys = [y for y in range(height) if any(v > 60 for v in mask[y])]
    xs = [x for x in range(width) if any(mask[y][x] > 60 for y in ys)]
    top, bottom, left, right = ys[0], ys[-1] + 1, xs[0], xs[-1] + 1
    box_w, box_h = right - left, bottom - top
    for density, size in SIZES.items():
        inner = size * (1 - 2 * PADDING)
        scale = inner / max(box_w, box_h)
        out_w, out_h = box_w * scale, box_h * scale
        off_x, off_y = (size - out_w) / 2, (size - out_h) / 2
        alpha = []
        for oy in range(size):  # each output pixel: the average of the logo pixels it covers
            row = []
            for ox in range(size):
                x0, x1 = (ox - off_x) / scale + left, (ox + 1 - off_x) / scale + left
                y0, y1 = (oy - off_y) / scale + top, (oy + 1 - off_y) / scale + top
                xa, xb = max(int(x0), left), min(int(x1 + 0.999), right)
                ya, yb = max(int(y0), top), min(int(y1 + 0.999), bottom)
                if xa >= xb or ya >= yb:
                    row.append(0)
                    continue
                total = sum(mask[y][x] for y in range(ya, yb) for x in range(xa, xb))
                row.append(min(255, round(total / ((xb - xa) * (yb - ya)) * 1.25)))  # a little bolder when small
            alpha.append(row)
        write_png(PROJECT / f"res/drawable-{density}/ic_notify.png", size, alpha)
        print(f"{density}: {size}x{size}")


if __name__ == "__main__":
    main()
