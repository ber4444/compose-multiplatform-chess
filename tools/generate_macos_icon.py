#!/usr/bin/env python3
"""Build app/macos/AppIcon.icns from the iOS app icon.

The iOS icon is a full-bleed 1024px square; iOS masks it, macOS does not. A Mac icon draws its own
shape: Apple's grid puts an 824px rounded rectangle (corner radius ~185px) on a transparent 1024px
canvas. Without that the Dock shows a hard-edged square, and recent macOS boxes non-conforming icons
in a grey tile. Requires Pillow and macOS's `iconutil`.

    python3 tools/generate_macos_icon.py
"""
import pathlib
import subprocess
import tempfile

from PIL import Image, ImageDraw

ROOT = pathlib.Path(__file__).resolve().parent.parent
SOURCE = ROOT / "iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/AppIcon.png"
OUTPUT = ROOT / "app/macos/AppIcon.icns"

CANVAS, ART, RADIUS = 1024, 824, 185
SUPERSAMPLE = 4  # draw the mask large and downscale, for smooth corners


def mac_icon() -> Image.Image:
    art = Image.open(SOURCE).convert("RGBA").resize((ART, ART), Image.LANCZOS)
    big = ART * SUPERSAMPLE
    mask = Image.new("L", (big, big), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, big - 1, big - 1), RADIUS * SUPERSAMPLE, fill=255)
    art.putalpha(mask.resize((ART, ART), Image.LANCZOS))
    canvas = Image.new("RGBA", (CANVAS, CANVAS), (0, 0, 0, 0))
    offset = (CANVAS - ART) // 2
    canvas.paste(art, (offset, offset), art)
    return canvas


def main() -> None:
    icon = mac_icon()
    with tempfile.TemporaryDirectory() as tmp:
        iconset = pathlib.Path(tmp) / "AppIcon.iconset"
        iconset.mkdir()
        for size in (16, 32, 128, 256, 512):
            icon.resize((size, size), Image.LANCZOS).save(iconset / f"icon_{size}x{size}.png")
            icon.resize((size * 2, size * 2), Image.LANCZOS).save(iconset / f"icon_{size}x{size}@2x.png")
        OUTPUT.parent.mkdir(parents=True, exist_ok=True)
        subprocess.run(["iconutil", "-c", "icns", str(iconset), "-o", str(OUTPUT)], check=True)
    print(f"wrote {OUTPUT.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
