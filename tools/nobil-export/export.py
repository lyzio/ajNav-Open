#!/usr/bin/env python3
"""NOBIL export for ajNav (design §4.4 C, decision D28).

Fetches the Sweden + Norway charging-station export from NOBIL with the project owner's key
(GitHub secret NOBIL_API_KEY), keeps only what the app needs, and writes:

  <out>/stations.json.gz   the slimmed stations (CCS fast chargers only, like Open Charge Map in the app)
  <out>/meta.json          date, counts, SHA-256 of stations.json.gz and the attribution line

The app downloads meta.json at most once a day and stations.json.gz only when the SHA changes.
NOBIL data is CC BY 4.0: "Data: NOBIL.no (CC BY 4.0)".

The key is read from the environment and never printed. Standard library only.
Exit code is non-zero if anything looks wrong, so the workflow keeps the previous file.
"""

import argparse
import datetime as dt
import gzip
import hashlib
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request

DATADUMP = "https://nobil.no/api/server/datadump.php"
COUNTRIES = ("SWE", "NOR")
ATTRIBUTION = "Data: NOBIL.no (CC BY 4.0)"
FORMAT_VERSION = 1
MIN_STATIONS = 500  # fewer than this means something went wrong; keep the previous file

# NOBIL attribute ids (API v3). Names are checked too, in case ids differ.
ST_AVAILABILITY = ("2", ("availability", "tilgjengelighet"))
ST_OPEN_24H = ("24", ("open 24h", "døgnåpen", "dognapen"))
CONN_TYPE = ("4", ("connection type", "kontakttype", "connector"))
CONN_CAPACITY = ("5", ("charging capacity", "ladeeffekt", "capacity"))
CONN_MODE = ("20", ("charging mode", "lademodus"))

KW = re.compile(r"(\d+(?:[.,]\d+)?)\s*kW", re.IGNORECASE)
POSITION = re.compile(r"\(?\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*\)?")


def fetch(country: str, key: str) -> dict:
    query = urllib.parse.urlencode({"apikey": key, "countrycode": country, "format": "json", "file": "false"})
    req = urllib.request.Request(f"{DATADUMP}?{query}", headers={"User-Agent": "ajNav-nobil-export (+https://github.com/lyzio/ajNav-Open)"})
    try:
        with urllib.request.urlopen(req, timeout=180) as resp:
            body = resp.read()
    except urllib.error.HTTPError as e:  # never print the URL: it contains the key
        raise RuntimeError(f"NOBIL answered HTTP {e.code} for {country}") from None
    except urllib.error.URLError as e:
        raise RuntimeError(f"Could not reach NOBIL for {country}: {e.reason}") from None
    try:
        return json.loads(body.decode("utf-8-sig"))
    except ValueError:
        raise RuntimeError(f"NOBIL sent something that isn't JSON for {country} ({len(body)} bytes)") from None


def _attr(group: dict, spec) -> dict | None:
    """Finds one attribute in a NOBIL attribute group by id, or else by name."""
    attr_id, names = spec
    if not isinstance(group, dict):
        return None
    if attr_id in group and isinstance(group[attr_id], dict):
        return group[attr_id]
    for a in group.values():
        if isinstance(a, dict) and str(a.get("attrname", "")).strip().lower() in names:
            return a
    return None


def _text(a: dict | None) -> str:
    if not a:
        return ""
    return str(a.get("trans") or a.get("attrval") or "").strip()


def _is_ccs(conn: dict) -> bool:
    t = _text(_attr(conn, CONN_TYPE)).lower()
    return "ccs" in t or "combo" in t


def _kw(conn: dict) -> float:
    m = KW.search(_text(_attr(conn, CONN_CAPACITY)))
    return float(m.group(1).replace(",", ".")) if m else 0.0


def slim(station: dict) -> list | None:
    """One NOBIL station → [id, name, lat, lon, operator, address, points, maxKw, open24h], or None to skip."""
    md = station.get("csmd") or {}
    attr = station.get("attr") or {}
    st = attr.get("st") or {}
    conns = [c for c in (attr.get("conn") or {}).values() if isinstance(c, dict)]

    ccs = [c for c in conns if _is_ccs(c)]
    if not ccs:
        return None  # the app plans with CCS fast chargers only
    availability = _text(_attr(st, ST_AVAILABILITY)).lower()
    if availability and availability not in ("public", "offentlig", "1"):
        return None  # visitors-only or private chargers are left out

    pos = POSITION.search(str(md.get("Position", "")))
    if not pos:
        return None
    lat, lon = float(pos.group(1)), float(pos.group(2))
    if not (54 <= lat <= 72 and 4 <= lon <= 32):
        return None

    sid = str(md.get("International_id") or "").strip() or f"{md.get('Land_code', '')}_{md.get('id', '')}"
    street = " ".join(x for x in (str(md.get("Street") or "").strip(), str(md.get("House_number") or "").strip()) if x)
    city = str(md.get("City") or "").strip()
    address = ", ".join(x for x in (street, city) if x)
    operator = str(md.get("Operator") or md.get("Owned_by") or "").strip()
    points = md.get("Number_charging_points")
    try:
        points = int(points) if points not in (None, "") else len(conns)
    except (TypeError, ValueError):
        points = len(conns)
    open24 = 1 if _text(_attr(st, ST_OPEN_24H)).lower() in ("yes", "ja", "1", "true") else 0
    max_kw = round(max((_kw(c) for c in ccs), default=0.0), 1)
    name = str(md.get("name") or "").strip() or address or sid
    return [sid, name, round(lat, 6), round(lon, 6), operator, address, points, max_kw, open24]


def build(dumps: dict[str, dict], today: str) -> tuple[bytes, dict]:
    stations = []
    counts = {}
    for country, dump in dumps.items():
        rows = [r for r in (slim(s) for s in dump.get("chargerstations", [])) if r]
        counts[country] = len(rows)
        stations.extend(rows)
    stations.sort(key=lambda r: r[0])
    payload = {
        "version": FORMAT_VERSION,
        "generated": today,
        "attribution": ATTRIBUTION,
        "fields": ["id", "name", "lat", "lon", "operator", "address", "points", "maxKw", "open24h"],
        "stations": stations,
    }
    raw = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    data = gzip.compress(raw, compresslevel=9, mtime=0)  # mtime=0: same data → same SHA
    meta = {
        "version": FORMAT_VERSION,
        "generated": today,
        "attribution": ATTRIBUTION,
        "counts": counts,
        "total": len(stations),
        "sha256": hashlib.sha256(data).hexdigest(),
        "bytes": len(data),
    }
    return data, meta


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--out", required=True)
    args = p.parse_args()
    key = os.environ.get("NOBIL_API_KEY", "").strip()
    if not key:
        print("NOBIL_API_KEY is not set; nothing exported.", file=sys.stderr)
        return 2
    try:
        dumps = {c: fetch(c, key) for c in COUNTRIES}
    except RuntimeError as e:
        print(f"Export failed, previous file kept: {e}", file=sys.stderr)
        return 1
    data, meta = build(dumps, dt.date.today().isoformat())
    if meta["total"] < MIN_STATIONS or min(meta["counts"].values()) == 0:
        print(f"Export looks wrong ({meta['counts']}); previous file kept.", file=sys.stderr)
        return 1
    os.makedirs(args.out, exist_ok=True)
    with open(os.path.join(args.out, "stations.json.gz"), "wb") as f:
        f.write(data)
    with open(os.path.join(args.out, "meta.json"), "w", encoding="utf-8") as f:
        json.dump(meta, f, indent=2)
    print(f"Exported {meta['total']} stations {meta['counts']}, {meta['bytes']} bytes, sha256 {meta['sha256'][:12]}…")
    return 0


if __name__ == "__main__":
    sys.exit(main())
