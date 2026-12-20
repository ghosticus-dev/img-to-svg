"""Optional independent check for one local quality run. See SETUP.md."""
import csv
import io
import sys
from pathlib import Path
from xml.etree import ElementTree

import ezdxf
import numpy as np
import resvg_py
import shapely as geo
from PIL import Image
from svgelements import Path as SvgPath, CubicBezier, Move


def read_dxf(path, expected, single=False):
    doc = ezdxf.readfile(path)
    audit = doc.audit()
    assert not audit.errors, (path, audit.errors)
    assert doc.dxfversion == "AC1018"
    edges = set()
    rings = []
    for entity in doc.modelspace():
        assert entity.dxftype() == "LWPOLYLINE"
        layer = entity.dxf.layer
        assert layer in expected and doc.layers.get(layer).rgb == tuple(bytes.fromhex(layer[4:]))
        pts = [(float(x), float(y)) for x,y in entity.get_points("xy")]
        assert entity.closed or single
        if entity.closed:
            assert len(pts) >= 3
            pts.append(pts[0])
            rings.append((layer, geo.LinearRing(pts)))
        for a,b in zip(pts, pts[1:]):
            edge = tuple(sorted((a,b)))
            assert a != b and (not single or edge not in edges)
            edges.add(edge)
    return rings, edges, len(audit.fixes)


def svg_ring(subpath):
    points = []
    for segment in subpath:
        if isinstance(segment, Move):
            points.append(tuple(segment.end))
        elif isinstance(segment, CubicBezier):
            points.extend(tuple(segment.point(k/64)) for k in range(1,65))
        elif tuple(segment.end) != points[-1]:
            points.append(tuple(segment.end))
    assert points[0] == points[-1]
    return geo.LinearRing(points)


def check(folder, source, reference):
    svg = folder / "trace.svg"
    raster = Image.open(io.BytesIO(resvg_py.svg_to_bytes(svg_path=str(svg)))).convert("RGBA")
    assert raster.size == source.size
    backdrop = Image.new("RGBA",source.size,"#dddddd")
    rendered = Image.alpha_composite(backdrop,raster)
    rendered.save(folder / "render.png")
    doc = ElementTree.parse(svg)
    groups = {g.attrib["id"]: g for g in doc.getroot()}
    flat = np.asarray(Image.open(folder / "flat.png").convert("RGBA"))
    h,w = flat.shape[:2]
    x = np.arange(w)[None,:]+0.5
    y = np.arange(h)[:,None]+0.5
    colors = np.zeros_like(flat)
    overlaps = invalid = 0
    rings, edges, fixes = read_dxf(folder/"trace.dxf",groups)
    segments = sum(len(r.coords)-1 for _,r in rings)
    pos = 0
    painted = geo.Polygon()
    overlap_area = 0.0
    for name, group in groups.items():
        single = folder / name
        d = group.find("{*}path").attrib["d"]
        assert group.attrib["fill"] == "#"+name[4:]
        assert ElementTree.parse(single.with_suffix(".svg")).find(".//{*}path").attrib["d"] == d
        assert resvg_py.svg_to_bytes(svg_path=str(single.with_suffix(".svg")))
        individual, _, repaired = read_dxf(single.with_suffix(".dxf"),{name})
        fixes += repaired
        mask = np.zeros((h,w),dtype=bool)
        ink = geo.Polygon()
        for i, subpath in enumerate(SvgPath(d).as_subpaths()):
            ring = svg_ring(subpath)
            layer, cad = rings[pos]
            assert layer == name and cad.equals_exact(individual[i][1],0)
            invalid += int(not ring.is_valid or not cad.is_valid)
            # CAD coordinates reflected back to image space.
            poly = geo.Polygon(ring)
            ink = ink.symmetric_difference(poly)
            flipped = geo.LinearRing([(a,h-b) for a,b in cad.coords])
            assert ring.hausdorff_distance(flipped) <= 0.11, (folder, name, pos)
            a,b,c,e = map(int,poly.bounds)
            tile = np.s_[b:e+1,a:c+1]
            mask[tile] ^= geo.contains_xy(poly,x[:,a:c+1],y[b:e+1,:])
            pos += 1
        assert len(individual) == i+1
        overlap_area += painted.intersection(ink).area
        painted = painted.union(ink)
        overlaps += np.count_nonzero(mask & (colors[:,:,3] != 0))
        colors[mask] = list(bytes.fromhex(name[4:]))+[255]
    assert pos == len(rings)
    unique = folder / "single-pass.dxf"
    if unique.exists():
        _, cut, repaired = read_dxf(unique,groups,True)
        assert cut == edges
        fixes += repaired
    foreground = reference[:,:,3] > 0
    area = foreground.sum()
    own = flat[:,:,3] > 0
    shape = colors[:,:,3] > 0
    deviation = np.any(colors != flat,axis=2).sum()/own.sum()
    # Compare on a fixed foreground. Charge omissions the maximum channel error.
    delta = np.abs(np.asarray(source.convert("RGB"),float)-colors[:,:,:3])
    delta[~shape] = 255
    return [folder.name, round(100*deviation,4),
            round(100*np.count_nonzero(shape ^ foreground)/area,4),
            round(delta[foreground].mean(),4),invalid,overlaps,segments,len(edges),fixes,round(overlap_area,6)]


def main(input_file):
    source = Image.open(input_file)
    root = Path("fixtures/outputs/ia") / input_file.stem
    ref = np.asarray(Image.open(root/"reference/flat.png").convert("RGBA"))
    fields = "mode,maskPct,silhouettePct,foregroundMAE,invalid,overlaps,edges,unique,repairs,overlapArea"
    with (root/"validation.csv").open("w",newline="") as out:
        writer = csv.writer(out)
        writer.writerow(fields.split(","))
        for mode in ("reference","clean","balanced","detailed"):
            row = check(root/mode,source,ref)
            print(input_file.stem,*row,flush=True)
            writer.writerow(row)
            assert row[4] == row[5] == row[9] == 0
            if mode == "reference":
                baseline = row[3]
                assert row[1] == row[2] == 0
            else:
                # Review thresholds for flat artwork at the fixture scale.
                assert row[1] <= {"clean": 1.6, "balanced": 1.2, "detailed": 0.6}[mode]
                assert row[2] <= 0.5 and row[3] <= baseline + 1.0
    for mode in ("clean","balanced","detailed"):
        for name in ("render","overlay"):
            images = [Image.open(root/m/(name+".png")) for m in ("reference",mode)]
            pair = Image.new("RGB",(2*source.width,source.height))
            for i,im in enumerate(images):
                pair.paste(im,(i*source.width,0))
            pair.save(root/mode/("before-after-"+name+".png"))


if __name__ == "__main__":
    main(Path(sys.argv[1]))
