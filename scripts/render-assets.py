#!/usr/bin/env python3
"""
Generates Play Store hi-res 512x512 icon (store/icon-512.png) and Wear OS Tile preview
(res/drawable-nodpi/tile_preview.png) using pure Python stdlib (zero external dependencies).
"""
import math
import os
import struct
import zlib


def write_png(path: str, w: int, h: int, rgba: bytearray):
    os.makedirs(os.path.dirname(path), exist_ok=True)

    def chunk(tag: bytes, data: bytes) -> bytes:
        return (
            struct.pack(">I", len(data))
            + tag
            + data
            + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
        )

    raw = bytearray()
    stride = w * 4
    for y in range(h):
        raw.append(0)
        raw.extend(rgba[y * stride : (y + 1) * stride])
    ihdr = struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)
    png = (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", ihdr)
        + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
        + chunk(b"IEND", b"")
    )
    with open(path, "wb") as f:
        f.write(png)


def dist_seg(px: float, py: float, x1: float, y1: float, x2: float, y2: float) -> float:
    dx, dy = x2 - x1, y2 - y1
    l2 = dx * dx + dy * dy
    if l2 == 0.0:
        return math.hypot(px - x1, py - y1)
    t = max(0.0, min(1.0, ((px - x1) * dx + (py - y1) * dy) / l2))
    return math.hypot(px - (x1 + t * dx), py - (y1 + t * dy))


def dist_arc(px: float, py: float, cx: float, cy: float, radius: float, ang_min: float, ang_max: float) -> float:
    """Signed-unsigned distance to a circular arc with round caps (angles in radians)."""
    dx, dy = px - cx, py - cy
    ang = math.atan2(dy, dx)
    # Normalize angle difference into [-pi, pi] relative to arc midpoint
    mid = 0.5 * (ang_min + ang_max)
    half = 0.5 * (ang_max - ang_min)
    diff = (ang - mid + math.pi) % (2.0 * math.pi) - math.pi
    if abs(diff) <= half:
        return abs(math.hypot(dx, dy) - radius)
    # Distance to nearest arc endpoint
    ax1, ay1 = cx + radius * math.cos(ang_min), cy + radius * math.sin(ang_min)
    ax2, ay2 = cx + radius * math.cos(ang_max), cy + radius * math.sin(ang_max)
    return min(math.hypot(px - ax1, py - ay1), math.hypot(px - ax2, py - ay2))


def dist_rounded_rect(px: float, py: float, cx: float, cy: float, hw: float, hh: float, r: float) -> float:
    qx = abs(px - cx) - (hw - r)
    qy = abs(py - cy) - (hh - r)
    return math.hypot(max(qx, 0.0), max(qy, 0.0)) + min(max(qx, qy), 0.0) - r


def blend(buf: bytearray, idx: int, r: int, g: int, b: int, a: float):
    if a <= 0.0:
        return
    a = min(1.0, a)
    inv = 1.0 - a
    buf[idx] = int(round(buf[idx] * inv + r * a))
    buf[idx + 1] = int(round(buf[idx + 1] * inv + g * a))
    buf[idx + 2] = int(round(buf[idx + 2] * inv + b * a))
    buf[idx + 3] = 255


def render_icon(out_path: str, size: int = 512):
    buf = bytearray(size * size * 4)
    # Deep midnight background (#0B131D) matching iWear dark studio family
    for i in range(0, len(buf), 4):
        buf[i], buf[i + 1], buf[i + 2], buf[i + 3] = 11, 19, 29, 255

    s = size / 108.0
    cx = cy = 54.0 * s
    arc_half = math.radians(42.0)

    for y in range(size):
        py = y + 0.5
        for x in range(size):
            px = x + 0.5
            idx = (y * size + x) * 4

            # Subtle inner emerald radial glow behind beacon
            dist_c = math.hypot(px - cx, py - cy)
            if dist_c < 44.0 * s:
                glow = max(0.0, 1.0 - dist_c / (44.0 * s))
                blend(buf, idx, 22, 54, 62, 0.28 * glow * glow)

            # Outer subtle studio bezel ring (#1D354A)
            dr = abs(dist_c - 45.0 * s)
            if dr < 2.2 * s:
                aa = max(0.0, min(1.0, (1.4 * s - dr) / (0.8 * s) + 0.5))
                blend(buf, idx, 29, 53, 74, aa)

            # Outer emerald LoRa wave arcs (r=30, left & right)
            d_em_r = dist_arc(px, py, cx, cy, 30.0 * s, -arc_half, arc_half)
            d_em_l = dist_arc(px, py, cx, cy, 30.0 * s, math.pi - arc_half, math.pi + arc_half)
            d_em = min(d_em_r, d_em_l)
            hw_arc = 2.6 * s
            if d_em < hw_arc + 1.5:
                aa = max(0.0, min(1.0, hw_arc + 0.5 - d_em))
                blend(buf, idx, 52, 211, 153, aa)

            # Inner amber LoRa wave arcs (r=18, left & right)
            d_am_r = dist_arc(px, py, cx, cy, 18.0 * s, -arc_half, arc_half)
            d_am_l = dist_arc(px, py, cx, cy, 18.0 * s, math.pi - arc_half, math.pi + arc_half)
            d_am = min(d_am_r, d_am_l)
            if d_am < hw_arc + 1.5:
                aa = max(0.0, min(1.0, hw_arc + 0.5 - d_am))
                blend(buf, idx, 245, 158, 11, aa)

            # Cyan mast descending from beacon center
            d_mast = dist_seg(px, py, cx, 57.0 * s, cx, 79.0 * s)
            hw_mast = 2.25 * s
            if d_mast < hw_mast + 1.5:
                aa = max(0.0, min(1.0, hw_mast + 0.5 - d_mast))
                blend(buf, idx, 56, 189, 248, aa)

            # Crisp white center transceiver node orb (r=7)
            d_orb = dist_c - 7.0 * s
            if d_orb < 1.5:
                aa = max(0.0, min(1.0, 0.5 - d_orb))
                blend(buf, idx, 242, 246, 250, aa)

    write_png(out_path, size, size, buf)
    print(f"RENDERED_ICON: {out_path} ({os.path.getsize(out_path)} bytes)")


def render_tile_preview(out_path: str, size: int = 384):
    """Renders a clean circular Wear OS Tile preview on pure black (#000000)."""
    buf = bytearray(size * size * 4)
    for i in range(0, len(buf), 4):
        buf[i], buf[i + 1], buf[i + 2], buf[i + 3] = 0, 0, 0, 255

    s = size / 384.0
    cx = cy = 192.0 * s
    arc_half = math.radians(40.0)

    for y in range(size):
        py = y + 0.5
        for x in range(size):
            px = x + 0.5
            idx = (y * size + x) * 4

            # Subtle circular watch bezel outline
            dr = abs(math.hypot(px - cx, py - cy) - 186.0 * s)
            if dr < 2.2 * s:
                aa = max(0.0, min(1.0, 1.4 * s - dr + 0.5))
                blend(buf, idx, 38, 53, 71, aa)

            # Mini radio emblem at top (cx, 84)
            by = 84.0 * s
            d_em = min(
                dist_arc(px, py, cx, by, 26.0 * s, -arc_half, arc_half),
                dist_arc(px, py, cx, by, 26.0 * s, math.pi - arc_half, math.pi + arc_half),
            )
            if d_em < 3.6 * s:
                blend(buf, idx, 52, 211, 153, max(0.0, min(1.0, 2.8 * s - d_em + 0.5)))

            d_am = min(
                dist_arc(px, py, cx, by, 15.0 * s, -arc_half, arc_half),
                dist_arc(px, py, cx, by, 15.0 * s, math.pi - arc_half, math.pi + arc_half),
            )
            if d_am < 3.4 * s:
                blend(buf, idx, 245, 158, 11, max(0.0, min(1.0, 2.6 * s - d_am + 0.5)))

            d_dot = math.hypot(px - cx, py - by) - 5.5 * s
            if d_dot < 1.2:
                blend(buf, idx, 242, 246, 250, max(0.0, min(1.0, 0.5 - d_dot)))

            # Title & status indicator pills (clean abstract typography bars)
            d_t1 = dist_rounded_rect(px, py, cx, 134.0 * s, 72.0 * s, 6.5 * s, 6.5 * s)
            if d_t1 < 1.2:
                blend(buf, idx, 242, 246, 250, max(0.0, min(1.0, 0.5 - d_t1)))

            d_t2 = dist_rounded_rect(px, py, cx, 158.0 * s, 54.0 * s, 4.5 * s, 4.5 * s)
            if d_t2 < 1.2:
                blend(buf, idx, 56, 189, 248, max(0.0, min(1.0, 0.5 - d_t2)))

            # Primary Emerald CTA Pill ("Open Chat")
            d_cta = dist_rounded_rect(px, py, cx, 212.0 * s, 112.0 * s, 28.0 * s, 28.0 * s)
            if d_cta < 1.2:
                blend(buf, idx, 52, 211, 153, max(0.0, min(1.0, 0.5 - d_cta)))
            d_cta_lbl = dist_rounded_rect(px, py, cx, 212.0 * s, 46.0 * s, 5.5 * s, 5.5 * s)
            if d_cta_lbl < 1.2:
                blend(buf, idx, 6, 16, 24, max(0.0, min(1.0, 0.5 - d_cta_lbl)))

            # Secondary Row: Left pill ("Radio") & Right pill ("Setup")
            d_left = dist_rounded_rect(px, py, cx - 58.0 * s, 276.0 * s, 52.0 * s, 24.0 * s, 24.0 * s)
            if d_left < 1.2:
                blend(buf, idx, 28, 39, 54, max(0.0, min(1.0, 0.5 - d_left)))
            d_left_lbl = dist_rounded_rect(px, py, cx - 58.0 * s, 276.0 * s, 24.0 * s, 4.5 * s, 4.5 * s)
            if d_left_lbl < 1.2:
                blend(buf, idx, 242, 246, 250, max(0.0, min(1.0, 0.5 - d_left_lbl)))

            d_right = dist_rounded_rect(px, py, cx + 58.0 * s, 276.0 * s, 52.0 * s, 24.0 * s, 24.0 * s)
            if d_right < 1.2:
                blend(buf, idx, 18, 24, 33, max(0.0, min(1.0, 0.5 - d_right)))
            d_right_lbl = dist_rounded_rect(px, py, cx + 58.0 * s, 276.0 * s, 22.0 * s, 4.5 * s, 4.5 * s)
            if d_right_lbl < 1.2:
                blend(buf, idx, 142, 161, 181, max(0.0, min(1.0, 0.5 - d_right_lbl)))

    write_png(out_path, size, size, buf)
    print(f"RENDERED_TILE_PREVIEW: {out_path} ({os.path.getsize(out_path)} bytes)")


if __name__ == "__main__":
    base = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    render_icon(os.path.join(base, "store", "icon-512.png"), 512)
    render_tile_preview(os.path.join(base, "res", "drawable-nodpi", "tile_preview.png"), 384)
