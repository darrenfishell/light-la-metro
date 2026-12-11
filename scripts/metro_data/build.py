#!/usr/bin/env python3
"""Builds tool/src/main/assets/metro.json from LA Metro's GTFS feeds.

Usage: python3 scripts/metro_data/build.py [--refresh]

Downloads (and caches in .cache/) Metro's rail and bus GTFS from GitLab, Natural
Earth coastline, and OpenStreetMap roads/places via Overpass, then writes one
JSON asset that the tool reads at startup. Standard library only.
"""

import argparse
import collections
import csv
import datetime as dt
import io
import json
import math
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
CACHE = os.path.join(HERE, ".cache")
OUT = os.path.join(HERE, "..", "..", "tool", "src", "main", "assets", "metro.json")

SOURCES = {
    "gtfs_rail.zip": "https://gitlab.com/LACMTA/gtfs_rail/-/raw/master/gtfs_rail.zip",
    "gtfs_bus.zip": "https://gitlab.com/LACMTA/gtfs_bus/-/raw/master/gtfs_bus.zip",
    "ne_10m_coastline.geojson": "https://raw.githubusercontent.com/nvkelso/natural-earth-vector/master/geojson/ne_10m_coastline.geojson",
}

# Prefer public mirrors; the main overpass-api.de instance bans some automated clients.
OVERPASS_URLS = [
    "https://z.overpass-api.de/api/interpreter",
    "https://overpass.openstreetmap.fr/api/interpreter",
    "https://overpass-api.de/api/interpreter",
]

# Road classes drawn at increasing zoom. Skip *_link ramps — they balloon the asset.
ROAD_QUERIES = {
    "freeway": 'way["highway"~"^(motorway|trunk)$"]',
    # Primary only — secondary streets nearly double the asset for little orientation gain.
    "arterial": 'way["highway"="primary"]',
}
ROAD_SIMPLIFY_M = {"freeway": 120, "arterial": 80}

# Stable place types only — no cafes/shops that churn. Caps keep the asset small.
PLACE_QUERY = """
(
  nwr["aeroway"="aerodrome"]["name"]({bbox});
  nwr["amenity"="university"]["name"]({bbox});
  nwr["amenity"="college"]["name"]({bbox});
  nwr["amenity"="hospital"]["name"]["emergency"="yes"]({bbox});
  nwr["leisure"="stadium"]["name"]({bbox});
  nwr["tourism"="museum"]["name"]({bbox});
  nwr["leisure"="park"]["name"]["wikidata"]({bbox});
  nwr["shop"="mall"]["name"]({bbox});
);
"""
PLACE_KIND = {
    ("aeroway", "aerodrome"): "airport",
    ("amenity", "university"): "university",
    ("amenity", "college"): "university",
    ("amenity", "hospital"): "hospital",
    ("leisure", "stadium"): "stadium",
    ("tourism", "museum"): "museum",
    ("leisure", "park"): "park",
    ("shop", "mall"): "shopping",
}
PLACE_CAP = {"airport": 20, "university": 25, "hospital": 40, "stadium": 25, "museum": 40, "park": 60, "shopping": 30}
PLACE_MERGE_M = 350
# OSM campus/park tagging is noisy ("Chemistry", "Building 1111", unnamed lots).
PLACE_JUNK = re.compile(
    r"\b(building|bldg|hall|pool|chemistry|parking|garage|lot|wing|annex|dorm|"
    r"field\s*\d|room|lab|library|center\s*\d)\b",
    re.I,
)
PLACE_KEEP_UNIVERSITY = re.compile(
    r"\b(university|college|ucla|usc|cal\s*state|caltech|loyola|pepperdine|occidental)\b",
    re.I,
)

# letter, GTFS route_id, realtime agency, mode
LINES = [
    ("A", "801", "LACMTA_Rail", "rail"),
    ("B", "802", "LACMTA_Rail", "rail"),
    ("C", "803", "LACMTA_Rail", "rail"),
    ("D", "805", "LACMTA_Rail", "rail"),
    ("E", "804", "LACMTA_Rail", "rail"),
    ("K", "807", "LACMTA_Rail", "rail"),
    ("G", "901-13201", "LACMTA", "busway"),
    ("J", "910-13201", "LACMTA", "busway"),
]

BBOX = (33.70, 34.33, -118.65, -117.95)  # lat min, lat max, lon min, lon max
# south,west,north,east for Overpass bbox filters
OVERPASS_BBOX = f"{BBOX[0]},{BBOX[2]},{BBOX[1]},{BBOX[3]}"

RAIL_MERGE_M = 120
# Busway stops that belong to a rail station farther away than BUSWAY_MERGE_M.
BUSWAY_RENAME = {"Union Station Patsaouras Bus Plaza": "Union"}
BUSWAY_MERGE_M = 250

# Hand-placed anchors that should always show; kind drives zoom LOD with OSM places.
LANDMARKS = [
    ("LAX", 33.9416, -118.4085, "airport"),
    ("Dodger Stadium", 34.0739, -118.2400, "stadium"),
    ("SoFi Stadium", 33.9535, -118.3392, "stadium"),
    ("Hollywood Bowl", 34.1122, -118.3391, "stadium"),
    ("Santa Monica Pier", 34.0083, -118.4987, "landmark"),
    ("USC", 34.0224, -118.2851, "university"),
    ("Universal Studios", 34.1381, -118.3534, "landmark"),
    ("Griffith Observatory", 34.1184, -118.3004, "landmark"),
    ("Crypto.com Arena", 34.0430, -118.2673, "stadium"),
    ("Rose Bowl", 34.1613, -118.1676, "stadium"),
    ("Aquarium of the Pacific", 33.7621, -118.1967, "museum"),
    ("Getty Center", 34.0780, -118.4741, "museum"),
    ("UCLA", 34.0689, -118.4452, "university"),
    ("LACMA", 34.0639, -118.3592, "museum"),
    ("Hollywood Sign", 34.1341, -118.3215, "landmark"),
    ("Venice Beach", 33.9850, -118.4695, "park"),
    ("Burbank Airport", 34.2007, -118.3587, "airport"),
    ("Cal State LA", 34.0667, -118.1684, "university"),
    ("Port of LA", 33.7405, -118.2720, "landmark"),
    ("Pasadena City Hall", 34.1478, -118.1445, "landmark"),
]


def fetch(name, refresh):
    os.makedirs(CACHE, exist_ok=True)
    path = os.path.join(CACHE, name)
    if refresh or not os.path.exists(path):
        print(f"downloading {name}", file=sys.stderr)
        urllib.request.urlretrieve(SOURCES[name], path)
    return path


def read_csv(zf, name, keep=None):
    with zf.open(name) as raw:
        reader = csv.DictReader(io.TextIOWrapper(raw, encoding="utf-8-sig"))
        if keep is None:
            return list(reader)
        return [r for r in reader if keep(r)]


def meters(a, b):
    lat = math.radians((a[0] + b[0]) / 2)
    return math.hypot((a[0] - b[0]) * 111_320, (a[1] - b[1]) * 111_320 * math.cos(lat))


def clean_name(name):
    for suffix in (" - Upper Level",):
        name = name.replace(suffix, "")
    if " - Metro" in name:
        name = name.split(" - Metro")[0]
    if name.endswith(" Station"):
        name = name[: -len(" Station")]
    for suffix in (" E-Line", " K-Line", " A-Line"):
        if name.endswith(suffix):
            name = name[: -len(suffix)]
    return BUSWAY_RENAME.get(name.strip(), name.strip())


def is_minor_busway_stop(name):
    keys = ("Station", "Transit Center", "Transitway", "Bus Plaza", "Busway")
    return not any(k in name for k in keys)


def gtfs_minutes(t):
    h, m, s = (int(x) for x in t.split(":"))
    return h * 60 + m + (1 if s >= 30 else 0)


def day_type(cal):
    if cal["saturday"] == "1":
        return "Saturday"
    if cal["sunday"] == "1":
        return "Sunday"
    return "Weekday"


def representative_dates(calendar, calendar_dates, today):
    """Pick one service date per day type: the first on/after today, else the latest."""
    dates = collections.defaultdict(set)
    for c in calendar:
        start = dt.datetime.strptime(c["start_date"], "%Y%m%d").date()
        end = dt.datetime.strptime(c["end_date"], "%Y%m%d").date()
        d = start
        while d <= end:
            if c[["monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"][d.weekday()]] == "1":
                dates[d].add(c["service_id"])
            d += dt.timedelta(days=1)
    for e in calendar_dates:
        d = dt.datetime.strptime(e["date"], "%Y%m%d").date()
        if e["exception_type"] == "1":
            dates[d].add(e["service_id"])
        elif e["exception_type"] == "2":
            dates[d].discard(e["service_id"])
    picked = {}
    for kind, weekdays in (("Weekday", range(0, 5)), ("Saturday", [5]), ("Sunday", [6])):
        candidates = sorted(d for d in dates if d.weekday() in weekdays and dates[d])
        if not candidates:
            continue
        upcoming = [d for d in candidates if d >= today]
        # skip holidays-looking thin days by preferring the date with the most services
        choice = upcoming[0] if upcoming else candidates[-1]
        picked[kind] = (choice, dates[choice])
    return picked


def simplify(points, tolerance_m):
    if len(points) < 3:
        return points
    keep = [False] * len(points)
    keep[0] = keep[-1] = True
    stack = [(0, len(points) - 1)]
    while stack:
        i, j = stack.pop()
        a, b = points[i], points[j]
        best, idx = 0.0, None
        for k in range(i + 1, j):
            d = point_segment_m(points[k], a, b)
            if d > best:
                best, idx = d, k
        if idx is not None and best > tolerance_m:
            keep[idx] = True
            stack.append((i, idx))
            stack.append((idx, j))
    return [p for p, k in zip(points, keep) if k]


def point_segment_m(p, a, b):
    lat0 = math.radians(a[0])
    def xy(q):
        return ((q[1] - a[1]) * 111_320 * math.cos(lat0), (q[0] - a[0]) * 111_320)
    px, py = xy(p)
    bx, by = xy(b)
    seg = bx * bx + by * by
    t = 0.0 if seg == 0 else max(0.0, min(1.0, (px * bx + py * by) / seg))
    return math.hypot(px - t * bx, py - t * by)


def rounded(points):
    return [[round(p[0], 5), round(p[1], 5)] for p in points]


class Feed:
    def __init__(self, path, route_ids):
        zf = zipfile.ZipFile(path)
        self.feed_info = read_csv(zf, "feed_info.txt")[0]
        self.routes = {r["route_id"]: r for r in read_csv(zf, "routes.txt") if r["route_id"] in route_ids}
        self.trips = {t["trip_id"]: t for t in read_csv(zf, "trips.txt", lambda r: r["route_id"] in route_ids)}
        self.stops = {s["stop_id"]: s for s in read_csv(zf, "stops.txt")}
        self.calendar = read_csv(zf, "calendar.txt")
        self.calendar_dates = read_csv(zf, "calendar_dates.txt")
        self.stop_times = collections.defaultdict(list)
        for r in read_csv(zf, "stop_times.txt", lambda r: r["trip_id"] in self.trips):
            self.stop_times[r["trip_id"]].append(
                (int(r["stop_sequence"]), r["stop_id"], r["departure_time"] or r["arrival_time"])
            )
        for v in self.stop_times.values():
            v.sort()
        shape_ids = {t["shape_id"] for t in self.trips.values()}
        self.shapes = collections.defaultdict(list)
        for r in read_csv(zf, "shapes.txt", lambda r: r["shape_id"] in shape_ids):
            self.shapes[r["shape_id"]].append(
                (int(r["shape_pt_sequence"]), float(r["shape_pt_lat"]), float(r["shape_pt_lon"]))
            )
        for v in self.shapes.values():
            v.sort()


def build(refresh):
    rail = Feed(fetch("gtfs_rail.zip", refresh), {l[1] for l in LINES if l[3] == "rail"})
    bus = Feed(fetch("gtfs_bus.zip", refresh), {l[1] for l in LINES if l[3] == "busway"})
    today = dt.date.today()

    # ---- patterns: dominant stop sequence per line + direction
    patterns = {}  # (letter, dir) -> dict
    for letter, route_id, agency, mode in LINES:
        feed = rail if mode == "rail" else bus
        counts = collections.Counter()
        shape_for = {}
        for tid, t in feed.trips.items():
            if t["route_id"] != route_id:
                continue
            seq = tuple(s for _, s, _ in feed.stop_times[tid])
            counts[(t["direction_id"], seq)] += 1
            shape_for.setdefault((t["direction_id"], seq), t["shape_id"])
        for (d, seq), _ in counts.most_common():
            if (letter, d) not in patterns:
                patterns[(letter, d)] = {"stops": list(seq), "shape": shape_for[(d, seq)], "feed": feed}

    # ---- stations: rail parents, busway stops grouped by name, then proximity merges
    def stop_pos(feed, sid):
        s = feed.stops[sid]
        return (float(s["stop_lat"]), float(s["stop_lon"]))

    groups = {}  # group id -> {"name","pos","stops":{stop_id: (feed, letter set)}, "mode"}
    stop_group = {}

    for (letter, d), p in patterns.items():
        feed = p["feed"]
        mode = "rail" if feed is rail else "busway"
        for sid in p["stops"]:
            if sid in stop_group:
                continue
            s = feed.stops[sid]
            if mode == "rail":
                gid = s.get("parent_station") or sid
                if gid not in groups:
                    parent = feed.stops.get(gid, s)
                    groups[gid] = {"name": clean_name(parent["stop_name"]),
                                   "pos": (float(parent["stop_lat"]), float(parent["stop_lon"])),
                                   "stops": {}, "mode": "rail"}
            else:
                name = clean_name(s["stop_name"])
                gid = None
                for g_id, g in groups.items():
                    if g["mode"] == "busway" and g["name"] == name and meters(g["pos"], stop_pos(feed, sid)) < 300:
                        gid = g_id
                        break
                if gid is None:
                    gid = "bw" + sid
                    groups[gid] = {"name": name, "pos": stop_pos(feed, sid), "stops": {}, "mode": "busway",
                                   "minor": letter == "J" and is_minor_busway_stop(s["stop_name"])}
            groups[gid]["stops"][sid] = mode
            stop_group[sid] = gid

    # merge nearby groups (rail+rail, busway into rail)
    alias = {g: g for g in groups}
    def root(g):
        while alias[g] != g:
            g = alias[g]
        return g
    ids = sorted(groups, key=lambda g: (groups[g]["mode"] != "rail", g))
    for i, a in enumerate(ids):
        for b in ids[i + 1:]:
            ga, gb = groups[root(a)], groups[root(b)]
            if root(a) == root(b):
                continue
            dist = meters(ga["pos"], gb["pos"])
            both_rail = ga["mode"] == "rail" and gb["mode"] == "rail"
            limit = RAIL_MERGE_M if both_rail else BUSWAY_MERGE_M
            if ga["mode"] == "busway" and gb["mode"] == "busway":
                continue
            if dist <= limit or (ga["name"] == gb["name"] and dist < 600):
                keep, drop = (root(a), root(b)) if ga["mode"] == "rail" else (root(b), root(a))
                groups[keep]["stops"].update(groups[drop]["stops"])
                alias[drop] = keep
    for sid in list(stop_group):
        stop_group[sid] = root(stop_group[sid])
    station_ids = sorted({stop_group[s] for s in stop_group})

    # ---- services at each platform stop
    letter_mode = {l[0]: l[3] for l in LINES}
    services = collections.defaultdict(list)  # station id -> list of service dicts
    for (letter, d), p in sorted(patterns.items()):
        runs = []
        for sid in p["stops"]:
            if not runs or runs[-1][0] != stop_group[sid]:
                runs.append((stop_group[sid], sid))
        st = [r[0] for r in runs]
        for i, (_, sid) in enumerate(runs):
            prev_st = st[i - 1] if i > 0 else None
            next_st = st[i + 1] if i + 1 < len(runs) else None
            services[st[i]].append({
                "line": letter, "dir": int(d), "stopId": sid,
                "platform": sid if letter_mode[letter] == "rail" else "bus-" + letter,
                "prev": prev_st, "next": next_st, "terminus": st[-1],
            })

    # ---- schedules per (stopId, line, dir) per day type
    sched = collections.defaultdict(lambda: collections.defaultdict(list))
    service_dates = {}
    for feed in (rail, bus):
        reps = representative_dates(feed.calendar, feed.calendar_dates, today)
        route_letter = {l[1]: l[0] for l in LINES}
        for kind, (date, active) in reps.items():
            service_dates.setdefault("rail" if feed is rail else "busway", {})[kind] = date.isoformat()
            for tid, t in feed.trips.items():
                if t["service_id"] not in active:
                    continue
                letter = route_letter[t["route_id"]]
                times = feed.stop_times[tid]
                for _, sid, tm in times[:-1]:
                    sched[(sid, letter, int(t["direction_id"]))][kind].append(gtfs_minutes(tm))

    # ---- curated data
    levels = json.load(open(os.path.join(HERE, "levels.json")))
    schematic = json.load(open(os.path.join(HERE, "schematic.json")))

    stations_out = []
    for gid in station_ids:
        g = groups[gid]
        svc = services[gid]
        lines_here = sorted({s["line"] for s in svc}, key=line_order)
        cur = levels.get(g["name"], {})
        plats = collections.OrderedDict()
        for s in svc:
            plats.setdefault(s["platform"], []).append(s)
        platforms_out = []
        for pid, ps in plats.items():
            departing = [s for s in ps if s["next"] is not None]
            tracks = derive_tracks(departing)
            plines = sorted({s["line"] for s in ps}, key=line_order)
            key = " ".join(plines)
            pc = cur.get("platforms", {}).get(key, {})
            platforms_out.append({
                "id": pid,
                "lines": plines,
                "mode": letter_mode[plines[0]],
                "label": pc.get("label"),
                "level": pc.get("level"),
                "stopIds": sorted({s["stopId"] for s in ps}),
                "tracks": [
                    {
                        "split": len({s["next"] for s in tr}) > 1,
                        "services": [
                            {
                                "line": s["line"], "dir": s["dir"], "next": s["next"], "terminus": s["terminus"],
                                "stopId": s["stopId"],
                                "schedule": {k: sorted(v) for k, v in sched[(s["stopId"], s["line"], s["dir"])].items()},
                            }
                            for s in sorted(tr, key=lambda s: (line_order(s["line"]), s["dir"]))
                        ],
                    }
                    for tr in tracks
                ],
            })
        platforms_out.sort(key=lambda p: (-(p["level"] if p["level"] is not None else 0), line_order(p["lines"][0])))
        stations_out.append({
            "id": gid,
            "name": g["name"],
            "lat": round(g["pos"][0], 5),
            "lon": round(g["pos"][1], 5),
            "lines": lines_here,
            "minor": bool(g.get("minor")) and g["mode"] == "busway",
            "levelsVerified": cur.get("verified", False) if cur else None,
            "transferNote": cur.get("note"),
            "platforms": platforms_out,
        })

    by_id = {s["id"]: s for s in stations_out}
    name_to_ids = collections.defaultdict(list)
    for s in stations_out:
        name_to_ids[s["name"]].append(s["id"])

    # ---- schematic: interpolate between hand-placed anchors along each line
    line_orders = {}
    for letter, *_ in LINES:
        seq = None
        for d in ("0", "1"):
            if (letter, d) in patterns:
                cand = [stop_group[s] for s in patterns[(letter, d)]["stops"]]
                if seq is None or len(cand) > len(seq):
                    seq = cand
        line_orders[letter] = seq
    positions = {}
    missing = []
    for letter, anchors in schematic["lines"].items():
        seq = line_orders[letter]
        names = [by_id[s]["name"] for s in seq]
        idx = []
        for a in anchors:
            if a[0] not in names:
                missing.append(f"{letter}: anchor '{a[0]}' not on line")
                continue
            idx.append((names.index(a[0]), a[1], a[2]))
        idx.sort()
        if idx and idx[0][0] > idx[-1][0]:
            idx.reverse()
        for (i0, x0, y0), (i1, x1, y1) in zip(idx, idx[1:]):
            step = 1 if i1 > i0 else -1
            n = abs(i1 - i0)
            for k, i in enumerate(range(i0, i1 + step, step)):
                t = k / n if n else 0
                positions.setdefault(seq[i], (round(x0 + (x1 - x0) * t, 2), round(y0 + (y1 - y0) * t, 2)))
    for (letter, d), p in patterns.items():
        seq = dedupe([stop_group[x] for x in p["stops"]])
        for i, sid in enumerate(seq):
            if sid in positions or by_id[sid]["minor"]:
                continue
            before = next((positions[x] for x in reversed(seq[:i]) if x in positions), None)
            after = next((positions[x] for x in seq[i + 1:] if x in positions), None)
            if before and after:
                positions[sid] = (round((before[0] + after[0]) / 2, 2), round((before[1] + after[1]) / 2, 2))
    for s in stations_out:
        if s["id"] in positions:
            s["sx"], s["sy"] = positions[s["id"]]
        elif not s["minor"]:
            missing.append(f"no schematic position: {s['name']} {s['lines']}")
    if missing:
        print("schematic gaps:\n  " + "\n  ".join(missing), file=sys.stderr)

    # ---- lines
    lines_out = []
    for letter, route_id, agency, mode in LINES:
        feed = rail if mode == "rail" else bus
        r = feed.routes[route_id]
        dirs = []
        geo = None
        for d in ("0", "1"):
            p = patterns.get((letter, d))
            if not p:
                continue
            seq = [stop_group[s] for s in p["stops"]]
            dirs.append({"dir": int(d), "terminus": seq[-1], "stations": dedupe(seq)})
            if geo is None:
                pts = [(lat, lon) for _, lat, lon in feed.shapes[p["shape"]]]
                geo = rounded(simplify(pts, 12))
        lines_out.append({
            "id": letter,
            "name": f"{letter} Line",
            "mode": mode,
            "kind": "busway" if mode == "busway" else ("subway" if r["route_type"] == "1" else "light_rail"),
            "agency": agency,
            "routeId": route_id,
            "color": "#" + r["route_color"],
            "directions": dirs,
            "geo": geo,
            "schematicStations": [s for s in dedupe(line_orders[letter]) if "sx" in by_id[s] and not by_id[s]["minor"]],
        })

    return {
        "generatedAt": dt.datetime.now(dt.timezone.utc).isoformat(timespec="seconds"),
        "feeds": {
            "rail": {"start": rail.feed_info.get("feed_start_date"), "end": rail.feed_info.get("feed_end_date")},
            "busway": {"start": bus.feed_info.get("feed_start_date"), "end": bus.feed_info.get("feed_end_date")},
        },
        "serviceDates": service_dates,
        "lines": lines_out,
        "stations": stations_out,
        "basemap": basemap(refresh, stations_out),
        "landmarks": build_landmarks(stations_out, refresh),
    }


def landmark_schematic(lat, lon, stations):
    candidates = [s for s in stations if "sx" in s and not s["minor"]]
    if not candidates:
        return {}
    near = min(candidates, key=lambda s: meters((lat, lon), (s["lat"], s["lon"])))
    return {"nearStation": near["id"]}


def build_landmarks(stations, refresh):
    """Hand anchors first, then OSM stable places that aren't already nearby."""
    out = []
    for name, lat, lon, kind in LANDMARKS:
        out.append({"name": name, "lat": lat, "lon": lon, "kind": kind, **landmark_schematic(lat, lon, stations)})

    by_kind = collections.defaultdict(list)
    for el in overpass_elements(PLACE_QUERY.format(bbox=OVERPASS_BBOX), "osm_places.json", refresh):
        tags = el.get("tags") or {}
        kind = place_kind(tags)
        if not kind:
            continue
        name = clean_place_name(tags.get("name", ""), kind)
        if not name:
            continue
        lat, lon = element_latlon(el)
        if lat is None or not (BBOX[0] <= lat <= BBOX[1] and BBOX[2] <= lon <= BBOX[3]):
            continue
        by_kind[kind].append((name, lat, lon))

    for kind, cap in PLACE_CAP.items():
        # Prefer shorter proper names; parks/malls get noisy otherwise.
        candidates = sorted(by_kind.get(kind, []), key=lambda t: (len(t[0]), t[0].lower()))
        kept = 0
        for name, lat, lon in candidates:
            if kept >= cap:
                break
            if any(meters((lat, lon), (p["lat"], p["lon"])) < PLACE_MERGE_M for p in out):
                continue
            out.append({"name": name, "lat": lat, "lon": lon, "kind": kind, **landmark_schematic(lat, lon, stations)})
            kept += 1
    return out


def place_kind(tags):
    for (key, value), kind in PLACE_KIND.items():
        if tags.get(key) == value:
            return kind
    return None


def clean_place_name(name, kind):
    name = " ".join(name.split())
    # Drop campus-building noise ("UCLA - Boelter Hall").
    if " - " in name and len(name) > 28:
        name = name.split(" - ", 1)[0].strip()
    if PLACE_JUNK.search(name):
        return ""
    if kind == "university" and not PLACE_KEEP_UNIVERSITY.search(name):
        return ""
    if kind == "park" and len(name) < 6:
        return ""
    return name[:40]


def element_latlon(el):
    if "lat" in el and "lon" in el:
        return el["lat"], el["lon"]
    if "center" in el:
        return el["center"]["lat"], el["center"]["lon"]
    geom = el.get("geometry") or []
    if geom:
        return geom[len(geom) // 2]["lat"], geom[len(geom) // 2]["lon"]
    return None, None


def dedupe(seq):
    out = []
    for s in seq:
        if not out or out[-1] != s:
            out.append(s)
    return out


def line_order(letter):
    return "ABCDEKGJ".index(letter)


def derive_tracks(departing):
    """Services sharing a next station, or a previous station, run on the same track."""
    parent = list(range(len(departing)))
    def find(i):
        while parent[i] != i:
            parent[i] = parent[parent[i]]
            i = parent[i]
        return i
    for i, a in enumerate(departing):
        for j in range(i + 1, len(departing)):
            b = departing[j]
            if a["next"] == b["next"] or (a["prev"] is not None and a["prev"] == b["prev"]):
                parent[find(i)] = find(j)
    groups = collections.OrderedDict()
    for i, s in enumerate(departing):
        groups.setdefault(find(i), []).append(s)
    return sorted(groups.values(), key=lambda tr: min((line_order(s["line"]), s["dir"]) for s in tr))


def overpass_elements(inner_ql, cache_name, refresh):
    """Run an Overpass query body (without the outer wrapper) and cache the JSON."""
    os.makedirs(CACHE, exist_ok=True)
    path = os.path.join(CACHE, cache_name)
    if refresh or not os.path.exists(path) or os.path.getsize(path) < 1000:
        # Tiny/error payloads (bans, empty mirrors) should not stick in the cache.
        query = f"[out:json][timeout:300];\n{inner_ql}\nout body center geom;"
        print(f"overpass {cache_name}", file=sys.stderr)
        body = urllib.parse.urlencode({"data": query}).encode("utf-8")
        last_err = None
        raw = None
        for url in OVERPASS_URLS:
            for attempt in range(3):
                try:
                    req = urllib.request.Request(
                        url, data=body, method="POST",
                        headers={"User-Agent": "light-la-metro-build/0.1 (stdlib; metro.json bake)"},
                    )
                    with urllib.request.urlopen(req, timeout=360) as resp:
                        raw = resp.read()
                    probe = json.loads(raw)
                    if probe.get("error"):
                        raise urllib.error.URLError(probe["error"])
                    if "elements" not in probe:
                        raise urllib.error.URLError("overpass response missing elements")
                    with open(path, "wb") as f:
                        f.write(raw)
                    print(f"  via {url} ({len(probe.get('elements', []))} elements)", file=sys.stderr)
                    last_err = None
                    break
                except (urllib.error.HTTPError, urllib.error.URLError, TimeoutError, json.JSONDecodeError) as err:
                    last_err = err
                    wait = 8 * (attempt + 1)
                    print(f"  {url} failed ({err}); retry in {wait}s", file=sys.stderr)
                    time.sleep(wait)
            if last_err is None:
                break
        if last_err is not None:
            raise last_err
    return json.load(open(path)).get("elements", [])


def basemap(refresh, stations):
    def inb(lon, lat):
        return BBOX[0] <= lat <= BBOX[1] and BBOX[2] <= lon <= BBOX[3]

    def clip_runs(coords):
        # Natural Earth is lon,lat; OSM geometry below is lat,lon already.
        runs, cur = [], []
        for lon, lat in coords:
            if inb(lon, lat):
                cur.append((lat, lon))
            elif cur:
                runs.append(cur)
                cur = []
        if cur:
            runs.append(cur)
        return [r for r in runs if len(r) > 1]

    def lines_of(geom):
        return geom["coordinates"] if geom["type"] == "MultiLineString" else [geom["coordinates"]]

    # Arterials only earn their keep near the network; freeways stay region-wide for orientation.
    hubs = [(s["lat"], s["lon"]) for s in stations if not s.get("minor")]
    arterial_radius_m = 1600

    def near_hub(pts):
        for p in pts[:: max(1, len(pts) // 4)]:
            for h in hubs:
                if meters(p, h) <= arterial_radius_m:
                    return True
        return False

    coast = []
    for f in json.load(open(fetch("ne_10m_coastline.geojson", refresh)))["features"]:
        for ln in lines_of(f["geometry"]):
            for run in clip_runs(ln):
                coast.append(rounded(simplify(run, 60)))

    roads = []
    for kind, selector in ROAD_QUERIES.items():
        ql = f"(\n  {selector}({OVERPASS_BBOX});\n);"
        for el in overpass_elements(ql, f"osm_roads_{kind}.json", refresh):
            geom = el.get("geometry") or []
            if len(geom) < 2:
                continue
            run, runs = [], []
            for p in [(p["lat"], p["lon"]) for p in geom]:
                if inb(p[1], p[0]):
                    run.append(p)
                elif run:
                    if len(run) > 1:
                        runs.append(run)
                    run = []
            if len(run) > 1:
                runs.append(run)
            tags = el.get("tags") or {}
            # Labels only on freeways with a route number — names bloat the JSON.
            label = tags.get("ref") if kind == "freeway" else None
            for r in runs:
                if kind == "arterial" and not near_hub(r):
                    continue
                roads.append({
                    "label": label,
                    "kind": kind,
                    "points": rounded(simplify(r, ROAD_SIMPLIFY_M[kind])),
                })
    return {"bbox": list(BBOX), "coast": coast, "roads": roads}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--refresh", action="store_true", help="re-download sources")
    args = ap.parse_args()
    data = build(args.refresh)
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w") as f:
        json.dump(data, f, separators=(",", ":"))
    print(f"wrote {os.path.relpath(OUT)} ({os.path.getsize(OUT) // 1024} KB): "
          f"{len(data['stations'])} stations, {len(data['lines'])} lines", file=sys.stderr)


if __name__ == "__main__":
    main()
