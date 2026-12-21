# Testing and Regression Methodology

Independent SVG rendering and DXF parsing checked the exported geometry. Synthetic fixtures targeted invariants and local reference images exercised broad tracing behavior. The regression baseline contained 144 SVG, 141 DXF and 108 PNG files that reproduced byte for byte at the geometry-hardening checkpoint. Platform build checks and owner runtime verification cover different behavior.

[Review testing procedures](https://github.com/ghosticus-dev/img-to-svg/blob/main/docs/TESTING.md) and [read the historical result](https://github.com/ghosticus-dev/img-to-svg/blob/main/docs/phases/phase-03a-geometry-hardening.md).
