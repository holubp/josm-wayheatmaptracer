"""Render figures from exported preview coordinates and actual z16 source pixels."""
from pathlib import Path
import math
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFont
from scenes import ORIGIN, R, generating_lines

OUT = Path(__file__).resolve().parent
W = 720
PITCH = 2*math.pi*R/(512*2**16)
INK = "#162532"
PAPER = "#f6f5ef"
INPUT = "#ffc466"
OUTPUT = "#53dbe6"
TITLES = {"bend": "Bright bend", "strands": "Two thin strands", "switchback": "Wrinkled switchback"}


def font(size):
    """Return the scalable Pillow font at the given pixel size."""
    return ImageFont.load_default(size=size)


def tile_values(root, case, x, y):
    """Read source pixels at local metric x and y with NumPy broadcasting."""
    gx = np.floor((x+ORIGIN[0]+np.pi*R)/PITCH).astype(int)
    gy = np.floor((np.pi*R-y-ORIGIN[1])/PITCH).astype(int)
    gx, gy = np.broadcast_arrays(gx, gy)
    values = np.zeros(gx.shape, dtype=np.uint8)
    for i in np.unique(gx//512):
        for j in np.unique(gy//512):
            mask = (gx//512 == i) & (gy//512 == j)
            raster = np.asarray(Image.open(root/case/f"16_{i}_{j}.png").convert("L"))
            values[mask] = raster[gy[mask] % 512, gx[mask] % 512]
    return values


def coords(root, case, method):
    """Load finite (east, north) pairs for one preview or its starting way.

    Raises ValueError if the run produced no preview or its coordinates are invalid.
    """
    directory = root / case
    if method in ("A", "B"):
        report = (directory / (method + ".txt")).read_text().splitlines()
        counts = [line.removeprefix("Choices ") for line in report if line.startswith("Choices ")]
        if len(counts) != 1 or not counts[0].isdecimal() or int(counts[0]) == 0:
            raise ValueError(f"{case}/{method}: run report confirms no preview or lacks a valid count")
    path = directory / (method + ".csv")
    points = np.loadtxt(path, delimiter=",", ndmin=2)
    if points.shape[0] < 2 or points.shape[1] != 2 or not np.isfinite(points).all():
        raise ValueError(f"{path}: expected at least two finite coordinate pairs")
    return points


def dashed(draw, points, color, width):
    """Draw a dashed polyline with continuous dash phase across vertices."""
    phase = 0.
    for a, b in zip(points, points[1:]):
        d = b-a
        length = np.linalg.norm(d)
        step = 0.
        while step < length:
            on = phase < 6
            chunk = min(length-step, (6 if on else 11)-phase)
            if on:
                draw.line([tuple(a+d*step/length), tuple(a+d*(step+chunk)/length)], fill=color, width=width)
            phase = (phase+chunk) % 11
            step += chunk


def map_panel(root, case, label, result=None, cuts=False):
    """Render one registered crop with its labelled overlays."""
    # Identical bounds and aspect for each recurrence of a case.
    left, right, bottom, top = (-44,44,-7,10) if case!="switchback" else (-36,26,-14,14)
    scale = W/(right-left)
    height = int(round((top-bottom)*scale))
    yy, xx = np.ogrid[:height, :W]
    raster = tile_values(root, case,left+(xx+.5)/scale,top-(yy+.5)/scale)
    panel = Image.new("RGB",(W,height+40),PAPER)
    panel.paste(Image.fromarray(raster).convert("RGB"),(0,40))
    d = ImageDraw.Draw(panel)
    d.text((10,5),label,font=font(23),fill=INK)
    def xy(points):
        return np.column_stack(((points[:,0]-left)*scale,40+(top-points[:,1])*scale))
    dashed(d, xy(coords(root, case,"input")),INPUT,2)
    if result is None or case == "switchback":
        for strand in generating_lines(case):
            pts = xy(strand)
            arc = np.r_[0., np.cumsum(np.linalg.norm(np.diff(pts, axis=0), axis=1))]
            for station in np.arange(0,arc[-1],16):
                x, y = [np.interp(station, arc, axis) for axis in pts.T]
                d.ellipse((x-2,y-2,x+2,y+2),fill="#c454ba",outline="#441640")
    if result:
        points = xy(coords(root, case,result))
        d.line([tuple(p) for p in points],fill="#063139",width=5)
        d.line([tuple(p) for p in points],fill=OUTPUT,width=2)
    if cuts:
        for x, marker in [(-16,"L"),(16,"R")]:
            px=(x-left)*scale
            d.line((px,65,px,height+40),fill="#efbbff",width=1)
            d.text((px+3,40),marker,font=font(17),fill="#efbbff",stroke_width=1,stroke_fill="black")
    return panel


def stack(file, panels, legend):
    """Save the supplied panels as a single PNG with a common legend."""
    image = Image.new("RGB",(W,44+sum(p.height for p in panels)),PAPER)
    y = 0
    for panel in panels:
        image.paste(panel,(0,y))
        y += panel.height
    ImageDraw.Draw(image).text((8,y+8),legend,font=font(18),fill=INK)
    image.save(OUT/(file+".png"),optimize=True)


def profiles(root):
    """Plot the source pixel values in the two marked cross-sections."""
    image = Image.new("RGB",(W,240),PAPER)
    d = ImageDraw.Draw(image)
    # A point for each source pixel centre in the two marked columns.
    y0 = (np.pi*R-ORIGIN[1])/PITCH
    rows = np.arange(int(y0)-7,int(y0)+8)
    ys = (y0-rows-.5)*PITCH
    for k,(x,title) in enumerate([(-16,"L   Left cut"),(16,"R   Right cut")]):
        start = k*360+45
        d.text((start,5),title,font=font(22),fill=INK)
        values = tile_values(root, "strands",x,ys)/255.
        points = [(start+(y+9)*15,186-134*s) for y,s in zip(ys,values) if -9<=y<=9]
        d.line((start,52,start,186,start+270,186),fill=INK,width=1)
        d.text((start-25,44),"1",font=font(16),fill=INK)
        d.text((start-25,168),"0",font=font(16),fill=INK)
        d.line(points,fill="#007683",width=3)
        for a,b in points:
            d.ellipse((a-2,b-2,a+2,b+2),fill=INK)
        for value in (-6,0,6):
            px = start+(value+9)*15
            d.text((px-12,189),str(value),font=font(16),fill=INK)
    d.text((100,215),"Sideways distance from the input way (metres)",font=font(19),fill=INK)
    return image


def render(root):
    """Write the paper panels using public inputs and run reports under root."""
    stack("examples",[map_panel(root, k,title,cuts=(k=="strands")) for k,title in TITLES.items()],
          "Amber dashes: input way. Purple dots: generating lines. White: signal.")
    profiles(root).save(OUT/"cross-sections.png",optimize=True)

    # Explanatory diagram. These marks do not represent an extra solver output.
    diagram = Image.new("RGB",(W,157),PAPER)
    draw = ImageDraw.Draw(diagram)
    draw.text((12,5),"Why one broad band can hide two strands",font=font(23),fill=INK)
    draw.text((12,55),"Fine view",font=font(20),fill=INK)
    draw.text((12,106),"Coarser view",font=font(20),fill=INK)
    for cx in (390,520):
        draw.rounded_rectangle((cx-29,55,cx+29,79),radius=12,fill="#287b82")
        draw.line((cx,49,cx,86),fill=INK,width=2)
    draw.rounded_rectangle((343,105,567,129),radius=12,fill="#82a4ae")
    draw.text((590,55),"2 centres",font=font(19),fill=INK)
    draw.text((590,106),"1 band",font=font(19),fill=INK)
    diagram.save(OUT/"bands.png",optimize=True)
    for method in ("Legacy","A","B"):
        stack("trace-"+method.lower(),[map_panel(root, k,TITLES[k]+"   /   "+method,method,k=="strands")
                                       for k in ("bend","strands")],
              "Solid cyan = selected preview. Dashed amber = original mapped way.")
    stack("smoothen",[map_panel(root, "switchback",label,m) for m,label in
                      [("Legacy","Selected Legacy preview"),("MEDIUM","Medium"),("STRONG","Strong")]],
          "Solid cyan: preview. Amber dashes: input way. Purple dots: generating line.")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("Usage: figures.py OUTPUT_DIRECTORY_WITH_EXPORTED_SCENES")
    render(Path(sys.argv[1]))
