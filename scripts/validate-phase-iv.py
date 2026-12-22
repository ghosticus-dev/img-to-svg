"""Checks the files from `gradlew :core:phaseIVExports` with resvg, ezdxf and shapely. See docs/TESTING.md."""
import io
import sys
from pathlib import Path
from xml.etree import ElementTree

import ezdxf
import numpy as np
import resvg_py
import shapely as geo
from PIL import Image

root = Path(sys.argv[1] if len(sys.argv) > 1 else "fixtures/outputs/iv/exports")
failed = 0
worst = 0
folders = sorted(p for p in root.iterdir() if p.is_dir())
for folder in folders:
    problems = []
    svg = folder / "out.svg"
    ElementTree.parse(svg)
    expected = np.asarray(Image.open(folder / "expected.png").convert("RGBA")).astype(int)
    rendered = Image.open(io.BytesIO(resvg_py.svg_to_bytes(svg_path=str(svg), dpi=96, width=expected.shape[1]))).convert("RGBA")
    actual = np.asarray(rendered).astype(int)
    if actual.shape != expected.shape:
        problems.append(f"SVG size {actual.shape} != {expected.shape}")
        share = 1.0
    else:
        # Two renderers never agree on antialiased edges, so count only clear differences.
        premultiplied = lambda a: np.dstack([a[..., :3] * a[..., 3:] // 255, a[..., 3]])
        difference = np.abs(premultiplied(actual) - premultiplied(expected)).max(axis=2) > 96
        inner = difference[1:-1, 1:-1] & difference[:-2, 1:-1] & difference[2:, 1:-1] & difference[1:-1, :-2] & difference[1:-1, 2:]
        share = difference.mean()
        if inner.any():
            problems.append(f"SVG differs in {int(inner.sum())} places wider than an edge")
    worst = max(worst, share)

    doc = ezdxf.readfile(folder / "out.dxf")
    if doc.audit().errors:
        problems.append(f"DXF audit: {doc.audit().errors[:2]}")
    areas = []
    for entity in doc.modelspace():
        polygon = geo.Polygon([(x, y) for x, y in entity.get_points("xy")])
        if entity.dxftype() != "LWPOLYLINE" or not entity.closed or not polygon.is_valid:
            problems.append(f"DXF contour on {entity.dxf.layer} is open or crosses itself")
        areas.append(polygon.area)
    want = sorted(float(a) for a in (folder / "areas.txt").read_text().split())
    if len(areas) != len(want):
        problems.append(f"DXF has {len(areas)} contours, expected {len(want)}")
    elif max(abs(a - b) / max(b, 4) for a, b in zip(sorted(areas), want)) > .01:
        problems.append("DXF contour areas differ by more than 1%")
    if problems:
        failed += 1
        print("FAIL", folder.name, "; ".join(problems[:4]))
print(f"{len(folders)} documents, {failed} failed, largest share of edge pixels that differ {worst:.3%}")
sys.exit(1 if failed or not folders else 0)
