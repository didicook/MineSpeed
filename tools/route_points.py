#!/usr/bin/env python3
"""Print points every ~step metres along an OSM way from vn_speed.sqlite (for GPS simulation / checks).
Usage: python3 route_points.py vn_speed.sqlite WAY_ID [step_m] [--reverse]"""
import sqlite3, struct, sys, math
def decode(b):
    lat, lon = struct.unpack_from("<ii", b, 0); pts = [(lat, lon)]; pos = 8
    def rv():
        nonlocal pos
        r = s = 0
        while True:
            v = b[pos]; pos += 1; r |= (v & 0x7F) << s; s += 7
            if not v & 0x80: return (r >> 1) ^ -(r & 1)
    while pos < len(b):
        lat += rv(); lon += rv(); pts.append((lat, lon))
    return [(a / 1e6, o / 1e6) for a, o in pts]
db = sqlite3.connect(sys.argv[1]); wid = int(sys.argv[2])
step = float(sys.argv[3]) if len(sys.argv) > 3 and not sys.argv[3].startswith("--") else 20
pts = decode(db.execute("SELECT geom FROM ways WHERE id=?", (wid,)).fetchone()[0])
if "--reverse" in sys.argv: pts.reverse()
def d(p, q):
    x = (q[1]-p[1]) * 111320 * math.cos(math.radians(p[0])); y = (q[0]-p[0]) * 110540; return math.hypot(x, y)
carry = 0.0
print(f"{pts[0][0]:.6f},{pts[0][1]:.6f}")
for p, q in zip(pts, pts[1:]):
    L = d(p, q); t = step - carry
    while t <= L:
        f = t / L; print(f"{p[0]+(q[0]-p[0])*f:.6f},{p[1]+(q[1]-p[1])*f:.6f}"); t += step
    carry = L - (t - step)
