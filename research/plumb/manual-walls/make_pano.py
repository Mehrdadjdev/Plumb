# Procedural 2:1 equirectangular "empty room" panorama, pure stdlib.
import math, struct, zlib, sys
W, H = 2048, 1024
EYE = 1.6   # eye height (m)
RX, RZ = 2.2, 1.8  # half room size; walls at x=±RX, z=±RZ
CEIL = 2.6
wall_cols = [(214, 200, 178), (190, 205, 214), (220, 214, 196), (200, 190, 205)]
rows = []
for j in range(H):
    lat = math.pi / 2 - (j + 0.5) / H * math.pi
    row = bytearray([0])
    cy = math.sin(lat); cr = math.cos(lat)
    for i in range(W):
        lon = (i + 0.5) / W * 2 * math.pi - math.pi
        dx = cr * math.sin(lon); dz = -cr * math.cos(lon); dy = cy
        # distance to the walls along the horizontal direction
        tx = (RX / abs(dx)) if abs(dx) > 1e-6 else 1e9
        tz = (RZ / abs(dz)) if abs(dz) > 1e-6 else 1e9
        t = min(tx, tz)
        y = EYE + dy * t
        if y < 0:  # floor
            tf = EYE / -dy; fx = dx * tf; fz = dz * tf
            c = (150, 118, 84) if (int(math.floor(fx * 2.5)) % 2 == 0) else (138, 108, 76)
            shade = 0.85 + 0.15 * min(1, tf / 4)
        elif y > CEIL:
            c = (236, 236, 232); shade = 1
        else:
            k = (0 if dx > 0 else 1) if tx < tz else (2 if dz > 0 else 3)
            c = wall_cols[k]
            px = dz * t if tx < tz else dx * t
            shade = 1.0
            if abs(y - 0.1) < 0.05: c = (240, 240, 236)  # skirting
            if k == 3 and -0.5 < px < 0.4 and y < 2.05: c = (120, 84, 52)  # door
            if k == 0 and -0.8 < px < 0.6 and 0.9 < y < 2.0: c = (170, 210, 235)  # window
            if tx < tz and abs(abs(dz * t) - RZ) < 0.02 or tz < tx and abs(abs(dx * t) - RX) < 0.02:
                c = (160, 150, 140)  # corner line
        row += bytes(int(v * shade) for v in c)
    rows.append(bytes(row))
raw = b"".join(rows)
def chunk(t, d): return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", W, H, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(raw, 6)) + chunk(b"IEND", b"")
open(sys.argv[1], "wb").write(png)
