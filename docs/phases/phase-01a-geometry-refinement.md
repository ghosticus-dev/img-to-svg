# Phase 01a · Geometry refinement

Fitted presets aimed to make contours easier to edit while protecting small features. The engine fit shared boundaries once and reused them in reverse, pinned junctions and rolled back unsafe fits to the underlying grid. Reference retained the original path. Optional single-pass DXF deduplicated coincident edges.

| Illustration | Reference anchors | Balanced anchors | Balanced silhouette deviation |
| --- | ---: | ---: | ---: |
| Simple flat-color illustration | 4,724 | 754 | 0.1179% |
| Intermediate-complexity illustration | 7,166 | 1,226 | 0.2456% |
| Complex illustration with a colored background | 12,494 | 2,164 | 0.2671% |

The final build passed 26 JVM tests. Each Reference combined SVG and DXF matched the prior baseline byte for byte. The independent harness rendered 108 SVG files with resvg and parsed 117 DXF files with ezdxf. Sampled rings passed validity checks and the DXF audit required no repairs.

The measured deviations apply to the reference set. Sampled curve validation has finite resolution, and global metrics can conceal small losses. CAD import and fabrication needed separate testing. The next phase reused the fitted exterior to form the backing.

[Implementation checkpoint](https://github.com/ghosticus-dev/img-to-svg/commit/88f7119) · [Development timeline](README.md)
