#!/usr/bin/env python3
"""Build the SQLite DB used by the Android speed-limit app from an OSM .pbf (schema v3).

Usage: .venv/bin/python build_speed_db.py ../../vietnam-261121.osm.pbf ../data/vn_speed.sqlite [--no-names]

Schema:
  ways(id INTEGER PK, highway TEXT, oneway INT, lanes INT NULL,
       limit_fwd INT, limit_bwd INT, limit_src INT,
       def_urban INT, def_rural INT, name TEXT NULL, geom BLOB)
     oneway    : 1 = only along node order, -1 = only against node order, 0 = both
     limit_fwd : km/h when travelling along node order, limit_bwd against it
     limit_src : bitmask, bit0 = limit_fwd inferred, bit1 = limit_bwd inferred (0 = both from OSM tags)
     def_urban / def_rural : default limit of this road class inside / outside built-up areas
                 (the app re-picks between them using cell_info at the car's position when inferred)
     geom      : points in way node order, coordinates as int (lat*1e6, lon*1e6):
                 first point = 2 x little-endian int32 (lat, lon), then for each next point
                 zigzag-varint(dlat), zigzag-varint(dlon)   [meta geom_encoding = delta-varint-v1]
  cells(cell INTEGER, way_id INTEGER, PK(cell, way_id)) WITHOUT ROWID
     cell = floor(lat/0.005)*100000 + floor(lon/0.005)   (~550 m grid)
  cell_info(cell INTEGER PK, urban INT)  -- only urban cells are stored; missing cell = rural
  meta(k TEXT PK, v TEXT)

Limit priority (passenger car):
  maxspeed:motorcar[:dir] > maxspeed:motorcar > maxspeed:[forward|backward] > maxspeed > default rules
Default rules (Thông tư 38/2024/TT-BGTVT, car / truck <= 3.5 t) — VERIFY against the official text:
  divided road or one-way with >= 2 lanes : urban 60, rural 90
  two-way undivided or one-way single lane: urban 50, rural 80
  motorway without tag                    : 80
  living_street                           : 20
"""
import osmium, sqlite3, struct, sys, os, math, re, time
from collections import Counter

CELL = 0.005
URBAN_THRESHOLD = 40          # residential ways in the 3x3 cell block => built-up area
HW = {"motorway", "trunk", "primary", "secondary", "tertiary", "motorway_link", "trunk_link", "primary_link",
      "secondary_link", "tertiary_link", "unclassified", "residential", "living_street"}
ALWAYS_URBAN = {"residential", "unclassified", "living_street", "motorway_link", "trunk_link", "primary_link",
                "secondary_link", "tertiary_link"}

args = [a for a in sys.argv[1:] if not a.startswith("--")]
if len(args) != 2:
    sys.exit(__doc__)
src, dst = args
KEEP_NAMES = "--no-names" not in sys.argv
t0 = time.time()
if os.path.exists(dst):
    os.remove(dst)
db = sqlite3.connect(dst)
db.executescript("""
PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF; PRAGMA temp_store=MEMORY; PRAGMA cache_size=-512000;
CREATE TABLE ways(id INTEGER PRIMARY KEY, highway TEXT, oneway INTEGER, lanes INTEGER,
                  limit_fwd INTEGER, limit_bwd INTEGER, limit_src INTEGER,
                  def_urban INTEGER, def_rural INTEGER, name TEXT, geom BLOB);
CREATE TABLE cells(cell INTEGER, way_id INTEGER, PRIMARY KEY(cell, way_id)) WITHOUT ROWID;
CREATE TABLE cell_info(cell INTEGER PRIMARY KEY, urban INTEGER);
CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT);
""")


def speed(v):
    """Parse an OSM maxspeed value into km/h (None if not numeric / implausible)."""
    if not v:
        return None
    m = re.match(r"^\s*(\d+)\s*(mph)?", v.split(";")[0])
    if not m:
        return None
    s = int(m.group(1))
    if m.group(2):
        s = round(s * 1.609)
    return s if 5 <= s <= 150 else None


def to_int(v):
    if not v:
        return None
    m = re.match(r"^\s*(\d+)", v)
    return int(m.group(1)) if m else None


def varint(n, out):
    n = (n << 1) ^ (n >> 63)          # zigzag
    while n >= 0x80:
        out.append((n & 0x7F) | 0x80)
        n >>= 7
    out.append(n)


def encode_geom(pts):
    ints = [(round(a * 1e6), round(o * 1e6)) for a, o in pts]
    out = bytearray(struct.pack("<ii", *ints[0]))
    for (a1, o1), (a2, o2) in zip(ints, ints[1:]):
        varint(a2 - a1, out); varint(o2 - o1, out)
    return bytes(out)


def defaults(hw, oneway, lanes):
    """(urban, rural) default limit for a road without maxspeed tag."""
    if hw == "living_street":
        return 20, 20
    if hw == "motorway":
        return 80, 80
    divided = oneway != 0 and (
        (lanes is not None and lanes >= 2) or (lanes is None and hw in ("trunk", "primary")))
    return (60, 90) if divided else (50, 80)


W, C = [], []
res_count = Counter()
stats = Counter()


def flush():
    db.executemany("INSERT INTO ways VALUES(?,?,?,?,?,?,?,?,?,?,?)", W)
    db.executemany("INSERT OR IGNORE INTO cells VALUES(?,?)", C)
    W.clear(); C.clear()


class H(osmium.SimpleHandler):
    def way(self, w):
        t = w.tags
        hw = t.get("highway")
        if hw not in HW:
            return
        try:
            pts = [(n.lat, n.lon) for n in w.nodes]
        except osmium.InvalidLocationError:
            return
        if len(pts) < 2:
            return
        ow = t.get("oneway")
        oneway = 1 if ow in ("yes", "1", "true") or (hw == "motorway" and ow != "no") \
            or t.get("junction") in ("roundabout", "circular") else (-1 if ow == "-1" else 0)
        lanes = to_int(t.get("lanes"))
        mc = speed(t.get("maxspeed:motorcar"))
        ms = speed(t.get("maxspeed"))
        fwd = speed(t.get("maxspeed:motorcar:forward")) or mc or speed(t.get("maxspeed:forward")) or ms
        bwd = speed(t.get("maxspeed:motorcar:backward")) or mc or speed(t.get("maxspeed:backward")) or ms
        src = (0 if fwd else 1) | (0 if bwd else 2)
        du, dr = defaults(hw, oneway, lanes)
        geom = encode_geom(pts)
        W.append((w.id, hw, oneway, lanes, fwd, bwd, src, du, dr, t.get("name") if KEEP_NAMES else None, geom))
        cs = set()
        for (a1, o1), (a2, o2) in zip(pts, pts[1:]):
            for cy in range(math.floor(min(a1, a2) / CELL), math.floor(max(a1, a2) / CELL) + 1):
                for cx in range(math.floor(min(o1, o2) / CELL), math.floor(max(o1, o2) / CELL) + 1):
                    cs.add(cy * 100000 + cx)
        C.extend((c, w.id) for c in cs)
        if hw == "residential":
            res_count.update(cs)
        stats["ways"] += 1
        stats["tagged"] += src != 3
        if len(W) >= 50000:
            flush()


H().apply_file(src, locations=True, idx="flex_mem")
flush()
print(f"pass 1 done in {time.time() - t0:.0f}s: {dict(stats)}", flush=True)

# --- built-up area detection: residential density in the 3x3 cell block ---
candidates = {(cy + dy) * 100000 + cx + dx
              for cy, cx in (divmod(c, 100000) for c in res_count) for dy in (-1, 0, 1) for dx in (-1, 0, 1)}
urban = []
for c in candidates:
    cy, cx = divmod(c, 100000)
    total = sum(res_count.get((cy + dy) * 100000 + cx + dx, 0) for dy in (-1, 0, 1) for dx in (-1, 0, 1))
    if total >= URBAN_THRESHOLD:
        urban.append(c)
db.executemany("INSERT INTO cell_info VALUES(?,1)", [(c,) for c in urban])
print(f"urban cells: {len(urban)} of {len(res_count)} cells with residential roads", flush=True)

# --- fill in inferred limits: urban if road class is always urban, else majority of the way's cells ---
db.executescript(f"""
CREATE TEMP TABLE wu AS
  SELECT c.way_id AS id, AVG(COALESCE(ci.urban, 0)) AS u FROM cells c
  LEFT JOIN cell_info ci ON ci.cell = c.cell GROUP BY c.way_id;
CREATE UNIQUE INDEX temp.wu_id ON wu(id);
UPDATE ways SET
  limit_fwd = COALESCE(limit_fwd, CASE WHEN highway IN ({",".join(repr(h) for h in ALWAYS_URBAN)})
      OR (SELECT u FROM wu WHERE wu.id = ways.id) >= 0.5 THEN def_urban ELSE def_rural END),
  limit_bwd = COALESCE(limit_bwd, CASE WHEN highway IN ({",".join(repr(h) for h in ALWAYS_URBAN)})
      OR (SELECT u FROM wu WHERE wu.id = ways.id) >= 0.5 THEN def_urban ELSE def_rural END);
DROP TABLE wu;
""")

hdr = osmium.io.Reader(src, osmium.osm.osm_entity_bits.NOTHING).header()
ts = hdr.get("osmosis_replication_timestamp") or hdr.get("timestamp")
if not ts:
    m = re.search(r"(\d{2})(\d{2})(\d{2})\.osm", os.path.basename(src))   # vietnam-YYMMDD.osm.pbf
    ts = f"20{m.group(1)}-{m.group(2)}-{m.group(3)}" if m else ""
db.executemany("INSERT INTO meta VALUES(?,?)", [
    ("source", os.path.basename(src)), ("osm_timestamp", ts), ("cell_deg", str(CELL)),
    ("urban_threshold", str(URBAN_THRESHOLD)), ("schema_version", "3"), ("geom_encoding", "delta-varint-v1"),
    ("built_at", time.strftime("%Y-%m-%dT%H:%M:%S"))])
db.commit()
db.execute("VACUUM")
db.close()
print(dict(stats), "urban cells:", len(urban), "size MB:", round(os.path.getsize(dst) / 1e6, 1),
      f"time: {time.time() - t0:.0f}s")
