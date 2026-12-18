#!/usr/bin/env python3
"""
Drive the Android emulator's GPS along a real route so the app behaves like it's in a car.

  python3 tools/fake_drive.py                      # default demo: downtown LA loop
  python3 tools/fake_drive.py 34.0522,-118.2437 34.0736,-118.2400 --mph 35

Fetches the route from the public OSRM server, then sends one GPS fix per second
(position + speed) via `adb emu geo fix`. Ctrl+C to stop.
"""
import argparse
import json
import math
import os
import subprocess
import time
import urllib.request

ADB = os.path.expanduser("~/Android/Sdk/platform-tools/adb")


def route(a, b):
    url = (f"https://router.project-osrm.org/route/v1/driving/"
           f"{a[1]},{a[0]};{b[1]},{b[0]}?overview=full&geometries=geojson")
    req = urllib.request.Request(url, headers={"User-Agent": "GameMapsPersonal/0.1 (dev tool)"})
    with urllib.request.urlopen(req, timeout=20) as r:
        coords = json.load(r)["routes"][0]["geometry"]["coordinates"]
    return [(lat, lng) for lng, lat in coords]


def dist_m(p, q):
    k = math.cos(math.radians(p[0]))
    return math.hypot((q[1] - p[1]) * k * 111_320, (q[0] - p[0]) * 110_540)


def bearing(p, q):
    y = math.sin(math.radians(q[1] - p[1])) * math.cos(math.radians(q[0]))
    x = (math.cos(math.radians(p[0])) * math.sin(math.radians(q[0]))
         - math.sin(math.radians(p[0])) * math.cos(math.radians(q[0])) * math.cos(math.radians(q[1] - p[1])))
    return (math.degrees(math.atan2(y, x)) + 360) % 360


def resample(pts, step_m):
    """Points every step_m meters along the polyline, each with its heading."""
    out, carry = [], 0.0
    for p, q in zip(pts, pts[1:]):
        seg = dist_m(p, q)
        if seg == 0:
            continue
        hdg = bearing(p, q)
        d = carry
        while d < seg:
            t = d / seg
            out.append(((p[0] + (q[0] - p[0]) * t, p[1] + (q[1] - p[1]) * t), hdg))
            d += step_m
        carry = d - seg
    return out


def nmea_coord(v, is_lat):
    hemi = ("N" if v >= 0 else "S") if is_lat else ("E" if v >= 0 else "W")
    v = abs(v)
    deg = int(v)
    mins = (v - deg) * 60
    return (f"{deg:02d}{mins:07.4f}" if is_lat else f"{deg:03d}{mins:07.4f}"), hemi


def gprmc(lat, lng, knots, course):
    t = time.gmtime()
    la, lah = nmea_coord(lat, True)
    lo, loh = nmea_coord(lng, False)
    body = (f"GPRMC,{time.strftime('%H%M%S', t)}.00,A,{la},{lah},{lo},{loh},"
            f"{knots:.1f},{course:.1f},{time.strftime('%d%m%y', t)},,,A")
    cs = 0
    for ch in body:
        cs ^= ord(ch)
    return f"${body}*{cs:02X}"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("start", nargs="?", default="34.0407,-118.2468")  # LA Live area
    ap.add_argument("end", nargs="?", default="34.0614,-118.2365")    # Chinatown
    ap.add_argument("--mph", type=float, default=30)
    a = ap.parse_args()
    start = tuple(map(float, a.start.split(",")))
    end = tuple(map(float, a.end.split(",")))

    mps = a.mph * 0.44704
    pts = resample(route(start, end), mps)  # one point per second
    print(f"Driving {len(pts)} s at {a.mph:g} mph. Ctrl+C to stop.", flush=True)
    for (lat, lng), hdg in pts:
        # geo fix <lng> <lat> <alt> <satellites> <knots>. The emulator doesn't pass a course;
        # the app derives heading from movement when GPS bearing is missing.
        subprocess.run([ADB, "-e", "emu", "geo", "fix", f"{lng:.6f}", f"{lat:.6f}", "0", "12",
                        f"{mps * 1.94384:.1f}"], stdout=subprocess.DEVNULL)
        time.sleep(1)
    print("Arrived.")


if __name__ == "__main__":
    main()
