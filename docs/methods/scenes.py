"""Generate the public analytic OSM inputs and grayscale PNG tiles. Units are metres."""
import math
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

import numpy as np
from PIL import Image

R = 6378137.
LAT = LON = .01
ORIGIN = R * math.radians(LON), R * math.asinh(math.tan(math.radians(LAT)))
CASES = ("bend", "strands", "switchback")


def hairpin():
    """Return the two straight arms and their semicircular connection in metres."""
    # Two parallel arms joined by a semicircle of radius 10 m.
    a = np.linspace(-np.pi / 2, np.pi / 2, 51)
    return np.vstack((np.column_stack((np.linspace(-32, 12, 45), np.full(45, -10))),
                      np.column_stack((12 + 10*np.cos(a), 10*np.sin(a)))[1:],
                      np.column_stack((np.linspace(12, -32, 45), np.full(45, 10)))[1:]))


def way(case):
    """Return the original mapped vertices for the named public scene."""
    if case == "switchback":
        path = hairpin()
        return path[:-1:6].tolist() + [path[-1].tolist()]
    return [(x, 0) for x in range(-40, 41, 8)]


def bend_height(x):
    """Return the generating centreline height at east coordinate x (metres)."""
    return 5 * np.cos(np.pi * np.clip(x, -40, 40) / 80)**2


def arm_wobble(x):
    """Return the lower arm’s lateral ripple at east coordinate x (metres)."""
    return 1.35*np.sin((x+32)*np.pi/5)*np.sin(np.pi*np.clip((x+32)/44, 0, 1))**2


def generating_lines(case):
    """Return the analytic centreline arrays used for the dotted reference."""
    x = np.linspace(-40, 40, 401)
    if case == "bend":
        return [np.column_stack((x, bend_height(x)))]
    if case == "strands":
        return [np.column_stack((x, np.full_like(x, y))) for y in (-2.8, 2.8)]
    path = hairpin()
    lower = (path[:, 0] <= 12) & (path[:, 1] == -10)
    path[lower, 1] += arm_wobble(path[lower, 0])
    return [path]


def signal(case, x, y):
    """Evaluate the scene’s unitless heat intensity on local metric coordinates."""
    if case == "bend":
        ridge = bend_height(x)
        return np.exp(-.5*((y-ridge)/1.3)**2)
    if case == "strands":
        weight = .5 + .4*np.tanh(x/5)
        return np.maximum((1.22-weight)*np.exp(-.5*((y+2.8)/.8)**2),
                          (.22+weight)*np.exp(-.5*((y-2.8)/.8)**2)).clip(0, 1)
    ripple = arm_wobble(x)
    arms = np.minimum(np.abs(y+10-ripple), np.abs(y-10))
    distance = np.where(x <= 12, np.hypot(np.minimum(x+32, 0), arms),
                        np.abs(np.hypot(x-12, y)-10))
    return np.exp(-.5*(distance/1.0)**2)


def tile_coords(z, tx, ty, columns, rows):
    """Map tile row and column indices to local metric pixel centres."""
    pitch = 2*np.pi*R/(512*2**z)
    return ((tx*512+columns+.5)*pitch-np.pi*R-ORIGIN[0],
            np.pi*R-(ty*512+rows+.5)*pitch-ORIGIN[1])


def generate(out):
    """Write the deterministic OSM and zoom 15/16 PNG files under out."""
    for case in CASES:
        directory = out / case
        directory.mkdir(parents=True, exist_ok=True)
        osm = ET.Element("osm", version="0.6", generator="methods-paper")
        ET.SubElement(osm, "bounds", minlat="0.008", minlon="0.008", maxlat="0.012", maxlon="0.012")
        nodes = way(case)
        for i, (x, y) in enumerate(nodes):
            ET.SubElement(osm, "node", id=str(1+i), version="1",
                          lon=str(math.degrees((ORIGIN[0]+x)/R)),
                          lat=str(math.degrees(math.atan(math.sinh((ORIGIN[1]+y)/R)))))
        w = ET.SubElement(osm, "way", id="110", version="1")
        for i in range(len(nodes)):
            ET.SubElement(w, "nd", ref=str(1+i))
        ET.SubElement(w, "tag", k="highway", v="path")
        ET.ElementTree(osm).write(directory / "scene.osm")
        rows, columns = np.ogrid[:512, :512]
        for z in (15, 16):
            span = 2*np.pi*R/2**z
            tx = int((ORIGIN[0]+np.pi*R)/span)
            ty = int((np.pi*R-ORIGIN[1])/span)
            for i in range(tx-1, tx+2):
                for j in range(ty-1, ty+2):
                    x, y = tile_coords(z, i, j, columns, rows)
                    base = 3+(columns*7+rows*3) % 37
                    pixels = np.rint(base+(253-base)*signal(case, x, y)).astype("uint8")
                    Image.fromarray(pixels).convert("RGB").save(directory/f"{z}_{i}_{j}.png")


if __name__ == "__main__":
    generate(Path(sys.argv[1]))
