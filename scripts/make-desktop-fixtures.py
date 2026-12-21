"""Generates the small synthetic images used by the desktop decoder tests.

The images are original drawings made here, not artwork. They are encoded with Pillow, whose
libwebp and libjpeg builds are independent of the Skia codecs the desktop app uses, so the tests
check real decoding of files produced elsewhere rather than a round trip through one library.

    python scripts/make-desktop-fixtures.py desktop/src/test/resources/fixtures
    python scripts/make-desktop-fixtures.py --references fixtures/reference-inputs

The second form writes lossless WebP and JPEG copies of your private reference PNGs into
<folder>/derived/ (ignored by Git) for the desktop reference parity test.

Requires Pillow (see SETUP.md). Output is deterministic for a given Pillow/libwebp version.
"""
import math
import sys
from pathlib import Path

from PIL import Image, features


def badge(width=120, height=90, opaque=False):
    """A badge: dark ring, red and blue halves, a soft half-transparent glow and a transparent surround."""
    img = Image.new("RGBA", (width, height))
    px = img.load()
    for y in range(height):
        for x in range(width):
            r = math.hypot(x - (width - 1) / 2, (y - (height - 1) / 2) * 1.25)
            if r >= 44:
                c = (255, 255, 255, 255) if opaque else (0, 0, 0, 0)
            elif r >= 40:
                c = (255, 255, 255, 255) if opaque else (32, 112, 64, 128)
            elif r >= 34:
                c = (28, 27, 25, 255)
            elif x < width // 2:
                c = (204, 51, 34, 255)
            else:
                c = (47, 95, 208, 255)
            px[x, y] = c
    return img


def main(out: Path):
    out.mkdir(parents=True, exist_ok=True)
    rgba = badge()
    opaque = badge(opaque=True).convert("RGB")
    rgba.save(out / "badge.png")
    # Lossless WebP must reproduce the PNG exactly; exact=True keeps colors under transparency.
    rgba.save(out / "badge-lossless.webp", lossless=True, exact=True, method=6)
    rgba.save(out / "badge-lossy.webp", quality=90, method=6, alpha_quality=100)
    opaque.save(out / "badge-opaque-lossy.webp", quality=85, method=6)
    opaque.save(out / "badge.jpg", quality=95, subsampling=0)
    # libwebp's own decoding of the lossy files, as references for Skia's decoder.
    Image.open(out / "badge-lossy.webp").convert("RGBA").save(out / "badge-lossy.libwebp.png")
    Image.open(out / "badge-opaque-lossy.webp").convert("RGBA").save(out / "badge-opaque-lossy.libwebp.png")
    Image.open(out / "badge.jpg").convert("RGBA").save(out / "badge.jpg.libjpeg.png")
    # An animated WebP: the first frame is used, as Android's BitmapFactory does.
    frames = [badge(), badge().transpose(Image.Transpose.FLIP_LEFT_RIGHT)]
    frames[0].save(out / "badge-animated.webp", save_all=True, append_images=frames[1:], duration=200, lossless=True, exact=True)
    print(f"Pillow {Image.__version__}, libwebp {features.version('webp')}, libjpeg {features.version('jpg')}")
    for f in sorted(out.iterdir()):
        print(f"{f.name:34} {f.stat().st_size:7} bytes")


def derive_references(folder: Path):
    out = folder / "derived"
    out.mkdir(exist_ok=True)
    for png in sorted(folder.glob("*.png")):
        img = Image.open(png).convert("RGBA")
        img.save(out / f"{png.stem}-lossless.webp", lossless=True, exact=True, method=4)
        flat = Image.new("RGBA", img.size, (255, 255, 255, 255))
        flat.alpha_composite(img)
        flat.convert("RGB").save(out / f"{png.stem}.jpg", quality=95)
        print(f"{png.name}: {img.size[0]}x{img.size[1]} -> derived/{png.stem}-lossless.webp, derived/{png.stem}.jpg")


if __name__ == "__main__":
    if len(sys.argv) > 2 and sys.argv[1] == "--references":
        derive_references(Path(sys.argv[2]))
    else:
        main(Path(sys.argv[1] if len(sys.argv) > 1 else "desktop/src/test/resources/fixtures"))
