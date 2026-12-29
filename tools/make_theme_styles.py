#!/usr/bin/env python3
"""Generate the Neon / Wasteland / Tactical / Space / Samurai map styles from the City style (gta.json).

Run from the repo root:  python3 tools/make_theme_styles.py
Each theme only changes colors, fonts and adds a few decorative layers; sources and
filters stay identical to gta.json so all themes show the same roads and places.
"""
import copy
import json
import os

ROOT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "styles")
BASE = json.load(open(os.path.join(ROOT, "gta.json"), encoding="utf-8"))


def layer(style, lid):
    return next(l for l in style["layers"] if l["id"] == lid)


def insert_before(style, lid, new):
    i = next(i for i, l in enumerate(style["layers"]) if l["id"] == lid)
    style["layers"].insert(i, new)


def glow(src_id, new_id, color, width_mult, blur, opacity):
    """A blurred, wider copy of a road layer drawn underneath it (neon glow)."""
    def make(style):
        src = layer(style, src_id)
        g = copy.deepcopy(src)
        g["id"] = new_id
        w = src["paint"]["line-width"]
        # Scale every stop value of the width interpolation.
        g["paint"] = {
            "line-color": color,
            "line-width": [w[0], w[1], w[2]] + [v * width_mult if i % 2 else v for i, v in enumerate(w[3:])],
            "line-blur": blur,
            "line-opacity": opacity,
        }
        insert_before(style, src_id, g)
    return make


def casing(src_id, new_id, color, width_mult):
    def make(style):
        src = layer(style, src_id)
        g = copy.deepcopy(src)
        g["id"] = new_id
        w = src["paint"]["line-width"]
        g["paint"] = {
            "line-color": color,
            "line-width": [w[0], w[1], w[2]] + [v * width_mult if i % 2 else v for i, v in enumerate(w[3:])],
        }
        insert_before(style, src_id, g)
    return make


def water_edge(color, opacity, width=1.2):
    def make(style):
        insert_before(style, "waterway", {
            "id": "water-edge", "type": "line", "source": "omt", "source-layer": "water",
            "paint": {"line-color": color, "line-width": width, "line-opacity": opacity},
        })
    return make


def widths(mult, *ids):
    """Thinner or heavier roads (run before glow/casing, which copy these widths)."""
    def make(style):
        for lid in ids:
            p = layer(style, lid)["paint"]
            w = p["line-width"]
            p["line-width"] = w[:3] + [round(v * mult, 2) if i % 2 else v for i, v in enumerate(w[3:])]
    return make


def build(name, colors, label, place, extras):
    s = copy.deepcopy(BASE)
    s["name"] = name
    layer(s, "background")["paint"]["background-color"] = colors["bg"]
    layer(s, "landcover-green")["paint"].update({"fill-color": colors["land"], "fill-opacity": colors.get("land_op", 0.6)})
    layer(s, "park")["paint"]["fill-color"] = colors["park"]
    layer(s, "water")["paint"]["fill-color"] = colors["water"]
    layer(s, "waterway")["paint"]["line-color"] = colors["waterway"]
    layer(s, "building")["paint"].update({"fill-color": colors["building"], "fill-outline-color": colors["building_edge"]})
    for lid, key in (("road-minor", "minor"), ("road-major", "major"), ("road-motorway", "motorway")):
        l = layer(s, lid)
        l["paint"]["line-color"] = colors[key]
        l.setdefault("layout", {}).update({"line-cap": "round", "line-join": "round"})
    rl = layer(s, "road-label")
    rl["paint"].update({"text-color": label["color"], "text-halo-color": label["halo"], "text-halo-width": 1.6})
    rl["layout"].update({"text-font": [label.get("font", "Noto Sans Bold")],
                         "text-transform": "uppercase", "text-letter-spacing": label.get("spacing", 0.08)})
    pl = layer(s, "place-label")
    pl["paint"].update({"text-color": place["color"], "text-halo-color": place["halo"], "text-halo-width": 1.6})
    pl["layout"].update({"text-letter-spacing": place.get("spacing", 0.14)})
    for e in extras:
        e(s)
    return s


THEMES = {
    # Night city under neon: dark navy, magenta avenues, cyan freeways that glow.
    "neon.json": build(
        "Neon",
        dict(bg="#07081a", land="#0a1d22", park="#0b2227", water="#040b1f", waterway="#0a3a5c",
             building="#10112a", building_edge="rgba(255,79,216,0.35)",
             minor="#3b2d6e", major="#ff4fd8", motorway="#3ef2ff"),
        dict(color="#d6f8ff", halo="#07081a", spacing=0.1),
        dict(color="#ff9bf0", halo="#07081a"),
        [glow("road-major", "road-major-glow", "#ff2fd0", 3.2, 6, 0.38),
         glow("road-motorway", "road-motorway-glow", "#00e5ff", 3.0, 8, 0.45),
         water_edge("#00e5ff", 0.55)],
    ),
    # Dusty ruins: rust and sand, faded olive scrub, murky water, stenciled labels.
    "wasteland.json": build(
        "Wasteland",
        dict(bg="#3a2c1f", land="#4a4128", land_op=0.55, park="#4c4a2a", water="#2c4440", waterway="#2c4440",
             building="#4d3b2a", building_edge="#2a1e14",
             minor="#7a5f3f", major="#b8915c", motorway="#e3b66a"),
        dict(color="#f2dcae", halo="#1f1710", spacing=0.12),
        dict(color="#ffb35c", halo="#1f1710", spacing=0.18),
        [casing("road-motorway", "road-motorway-casing", "#1f1710", 1.5),
         casing("road-major", "road-major-casing", "#2a1e14", 1.35),
         water_edge("#7a6a4a", 0.8)],
    ),
    # Ops map: near-black, green phosphor roads, amber objective route (set in code).
    "tactical.json": build(
        "Tactical",
        dict(bg="#0a110c", land="#0f1d12", park="#102415", water="#06171a", waterway="#0b2a2a",
             building="#13231a", building_edge="#2d5a3c",
             minor="#24432e", major="#4c8d5c", motorway="#8ff0a0"),
        dict(color="#b8ffc4", halo="#050a06", spacing=0.14),
        dict(color="#e8ffd0", halo="#050a06", spacing=0.2),
        [glow("road-motorway", "road-motorway-glow", "#8ff0a0", 2.4, 5, 0.25),
         water_edge("#2f8f6a", 0.6)],
    ),
    # Starship nav console: deep black, thin blue lines that glow; the course is orange (set in code).
    "space.json": build(
        "Space",
        dict(bg="#04060c", land="#070d17", park="#0a1420", water="#0a1a33", waterway="#10294d",
             building="#0c1c34", building_edge="rgba(95,184,255,0.4)",
             minor="#24466e", major="#3b86c9", motorway="#8fd0ff"),
        dict(color="#dceeff", halo="#04060c", spacing=0.14),
        dict(color="#ffb066", halo="#04060c", spacing=0.24),
        [widths(0.6, "road-minor", "road-major", "road-motorway"),
         glow("road-major", "road-major-glow", "#2f7fd0", 3.0, 6, 0.28),
         glow("road-motorway", "road-motorway-glow", "#5fb8ff", 3.0, 8, 0.38),
         water_edge("#2f7fd0", 0.7, 1.0)],
    ),
    # Ink on rice paper: black brush-stroke roads that bleed a little, grey-wash water, blossom-pink parks.
    # Road names are paper-colored so they read on top of the black strokes.
    "samurai.json": build(
        "Samurai",
        dict(bg="#f4eee0", land="#e6e2cc", park="#f3cfd3", water="#bcc8ca", waterway="#8d9c9f",
             building="#e5dac5", building_edge="#b3a68f",
             minor="#a0978a", major="#4b443c", motorway="#1d1a17"),
        dict(color="#fbf6ea", halo="#1d1a17", spacing=0.06),
        dict(color="#1d1a17", halo="#f4eee0", spacing=0.16),
        [glow("road-major", "road-major-bleed", "#1d1a17", 1.7, 3, 0.22),
         glow("road-motorway", "road-motorway-bleed", "#1d1a17", 1.6, 4, 0.3),
         water_edge("#5f6d70", 0.75, 1.6)],
    ),
}

for fname, style in THEMES.items():
    with open(os.path.join(ROOT, fname), "w", encoding="utf-8") as f:
        json.dump(style, f, indent=2)
    print("wrote", fname, len(style["layers"]), "layers")
