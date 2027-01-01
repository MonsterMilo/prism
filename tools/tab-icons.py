#!/usr/bin/env python3
"""Writes java/core/src/main/resources/prism/tab-icons.txt from Material Design Icons (npm @mdi/svg, unpacked).

    python3 tools/tab-icons.py <folder of @mdi/svg>/svg

Each line is an icon's name and its shape on a 24x24 canvas, as absolute M, L, C and Z only
(everything else is turned into those here), so Prism can draw it without an SVG library.
"""
import math, os, re, sys

# what blacklists (and Cubelify-style lists) use or are likely to: whole families, then single ones
FAMILIES = ("alert", "account", "alpha", "shield", "target", "crosshairs", "check", "close", "help", "information",
            "eye", "flag", "robot", "sword", "skull", "bug", "numeric", "star", "clock", "cancel", "incognito", "ghost",
            "exclamation", "lightning", "fire", "tag", "emoticon", "minus", "plus", "circle", "heart", "thumb")
ONE = ("archive-alert", "archive-alert-outline", "biohazard", "radioactive", "gavel", "hammer", "knife", "bow-arrow", "pistol", "gamepad-variant", "controller", "crown",
       "diamond", "cube", "square", "triangle", "hexagon", "octagon", "octagram", "decagram", "decagram-outline", "octagram-outline",
       "lock", "lock-open", "key", "magnify", "bell", "chevron-double-up", "chevron-up", "chevron-down", "trending-up", "movie-open",
       "filmstrip", "video", "history", "timer-sand", "cheese", "duck", "fish", "virus", "virus-outline", "bomb", "snake", "spider", "web",
       "ninja", "pirate", "run", "run-fast", "walk", "bed", "wrench", "cog", "server", "lan", "wifi", "database", "link", "link-off",
       "block-helper", "stop", "stop-circle", "hand-back-right", "fingerprint", "face-man", "human", "trophy", "medal", "gift", "cash")
ARGS = {"M": 2, "L": 2, "H": 1, "V": 1, "C": 6, "S": 4, "Q": 4, "T": 2, "A": 7, "Z": 0}
NUM = re.compile(r"[\s,]*([-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?)")
FLAG = re.compile(r"[\s,]*([01])")


def arc(x1, y1, rx, ry, phi, large, sweep, x2, y2):
    """An SVG arc as cubic curves (the SVG spec's conversion)."""
    if (x1, y1) == (x2, y2): return []
    rx, ry = abs(rx), abs(ry)
    if rx == 0 or ry == 0: return [("L", x2, y2)]
    phi = math.radians(phi); c, s = math.cos(phi), math.sin(phi)
    dx, dy = (x1 - x2) / 2, (y1 - y2) / 2
    xp, yp = c * dx + s * dy, -s * dx + c * dy
    lam = (xp / rx) ** 2 + (yp / ry) ** 2
    if lam > 1: rx *= math.sqrt(lam); ry *= math.sqrt(lam)
    d = (rx * yp) ** 2 + (ry * xp) ** 2
    k = math.sqrt(max(0, ((rx * ry) ** 2 - d) / d)) * (-1 if large == sweep else 1)
    cxp, cyp = k * rx * yp / ry, -k * ry * xp / rx
    cx, cy = c * cxp - s * cyp + (x1 + x2) / 2, s * cxp + c * cyp + (y1 + y2) / 2
    a1 = math.atan2((yp - cyp) / ry, (xp - cxp) / rx)
    da = math.atan2((-yp - cyp) / ry, (-xp - cxp) / rx) - a1
    if sweep and da < 0: da += 2 * math.pi
    if not sweep and da > 0: da -= 2 * math.pi
    n = max(1, math.ceil(abs(da) / (math.pi / 2) - 1e-9)); step = da / n; t = 4 / 3 * math.tan(step / 4)
    at = lambda u, v: (c * rx * u - s * ry * v + cx, s * rx * u + c * ry * v + cy)
    out = []
    for i in range(n):
        a, b = a1 + i * step, a1 + (i + 1) * step
        p = at(math.cos(a) - t * math.sin(a), math.sin(a) + t * math.cos(a))
        q = at(math.cos(b) + t * math.sin(b), math.sin(b) - t * math.cos(b))
        out.append(("C", *p, *q, *((x2, y2) if i == n - 1 else at(math.cos(b), math.sin(b)))))
    return out


def convert(d):
    pos, cmd, out = 0, None, []
    x = y = sx = sy = 0.0
    px = py = None; last = ""   # the curve before's control point, for S and T
    while True:
        m = re.compile(r"[\s,]*([A-Za-z])").match(d, pos)
        if m: cmd = m.group(1); pos = m.end()
        elif not d[pos:].strip(): break
        up = cmd.upper(); rel = cmd.islower(); a = []
        for i in range(ARGS[up]):
            m = (FLAG if up == "A" and i in (3, 4) else NUM).match(d, pos)
            a.append(float(m.group(1))); pos = m.end()
        if rel:
            if up == "H": a[0] += x
            elif up == "V": a[0] += y
            elif up == "A": a[5] += x; a[6] += y
            else: a = [v + (y if i % 2 else x) for i, v in enumerate(a)]
        if up == "M": out.append(("M", *a)); sx, sy = a; cmd = "l" if rel else "L"
        elif up == "L": out.append(("L", *a))
        elif up == "H": a = [a[0], y]; out.append(("L", *a))
        elif up == "V": a = [x, a[0]]; out.append(("L", *a))
        elif up in "CS":
            if up == "S": a = [*((2 * x - px, 2 * y - py) if last in ("C", "S") else (x, y)), *a]
            out.append(("C", *a)); px, py = a[2], a[3]
        elif up in "QT":
            if up == "T": a = [*((2 * x - px, 2 * y - py) if last in ("Q", "T") else (x, y)), *a]
            px, py = a[0], a[1]
            out.append(("C", x + 2 / 3 * (px - x), y + 2 / 3 * (py - y), a[2] + 2 / 3 * (px - a[2]), a[3] + 2 / 3 * (py - a[3]), a[2], a[3]))
        elif up == "A": out += arc(x, y, *a)
        if up == "Z": out.append(("Z",)); x, y = sx, sy
        else: x, y = a[-2], a[-1]
        last = up
    f = lambda v: ("%.2f" % v).rstrip("0").rstrip(".").replace("-0", "0") if abs(v) < 0.005 else ("%.2f" % v).rstrip("0").rstrip(".")
    return " ".join(" ".join([c[0]] + [f(v) for v in c[1:]]) for c in out)


def main():
    src = sys.argv[1]
    dest = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "java/core/src/main/resources/prism/tab-icons.txt")
    names = sorted(n[:-4] for n in os.listdir(src) if n.endswith(".svg"))
    keep = [n for n in names if n in ONE or any(n == f or n.startswith(f + "-") for f in FAMILIES)]
    missing = [n for n in ONE if n not in names]
    if missing: sys.exit("no such icons: " + ", ".join(missing))
    with open(dest, "w", newline="\n") as o:
        o.write("# Material Design Icons by Pictogrammers (https://pictogrammers.com), Apache License 2.0\n"
                "# (https://www.apache.org/licenses/LICENSE-2.0). Changed: paths rewritten as absolute M, L, C, Z by tools/tab-icons.py.\n")
        for n in keep:
            svg = open(os.path.join(src, n + ".svg")).read()
            o.write(n + " " + convert(re.search(r'<path d="([^"]+)"', svg).group(1)) + "\n")
    print(len(keep), "icons,", os.path.getsize(dest), "bytes")


main()
