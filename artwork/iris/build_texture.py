"""Build Iris's runtime pixels from original.gif. Requires ImageMagick 7 and Pillow."""

from pathlib import Path
import subprocess
import tempfile

from PIL import Image, ImageDraw


HERE = Path(__file__).resolve().parent
MAIN = HERE.parents[1] / "app/src/main"
SIZE = (122, 160)


def loading_ring(pose, phase, palette):
    """Put a small clockwise pixel indicator above the fringe; keep the face untouched."""
    result = pose.copy()
    draw = ImageDraw.Draw(result)
    dots = [(61, 21), (72, 25), (76, 36), (72, 47),
            (61, 51), (50, 47), (46, 36), (50, 25)]
    for index, (x, y) in enumerate(dots):
        age = (phase - index) % len(dots)
        color = palette[min(age, 3)]
        side = (7, 6, 5, 4)[min(age, 3)]
        left, top = x - side // 2, y - side // 2
        draw.rectangle((left, top, left + side - 1, top + side - 1), fill=color)
    return result


def nod(pose, distance):
    """Lower the smiling head. Compress the collar transition; keep the feet planted."""
    result = pose.copy()
    for y in range(99):
        shift = round(distance * min(1, (98 - y) / 18))
        result.paste(pose.crop((0, y - shift, SIZE[0], y - shift + 1)), (0, y))
    return result


def lean(pose, distance):
    """Shift existing pixel rows toward the shoulder, pivoting around the collar."""
    result = pose.copy()
    for y in range(102):
        shift = round(distance * (101 - y) / 100)
        result.paste(pose.crop((-shift, y, SIZE[0] - shift, y + 1)), (0, y))
    return result


def build():
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp)
        # The GIF uses local palettes and leaves one white update pixel at (0,0).
        # Only remove gray reachable from the edge. A global color key also erases hair.
        subprocess.run([
            "magick", str(HERE / "original.gif"), "-coalesce", "-alpha", "set",
            "-fuzz", "2%", "-fill", "none", "-draw", "color 2,2 floodfill",
            "-filter", "point", "-resize", "122x160!", "+repage", "-strip",
            str(path / "f%02d.png"),
        ], check=True)
        original = []
        for frame in sorted(path.glob("f*.png")):
            with Image.open(frame) as image:
                original.append(image.convert("RGBA"))
    if len(original) != 27:
        raise ValueError("Expected the original 27-frame Iris GIF")

    open_eyes, smile = original[6], original[14]
    # Keep the indicator colors stable while the original eyelids close underneath it.
    palette = [open_eyes.getpixel(p) for p in [(45, 68), (45, 74), (45, 78), (45, 59)]]
    rings = [loading_ring(open_eyes, phase, palette) for phase in range(8)]
    poses = original + [
        rings[0], rings[1],
        nod(smile, 3), nod(smile, 6), lean(open_eyes, 4), lean(open_eyes, 8),
    ] + rings[2:] + [
        loading_ring(original[11], 3, palette), loading_ring(original[12], 4, palette),
        loading_ring(original[16], 5, palette),
    ]
    texture = Image.new("RGBA", (9 * SIZE[0], 5 * SIZE[1]))
    for index, pose in enumerate(poses):
        texture.paste(pose, (index % 9 * SIZE[0], index // 9 * SIZE[1]))
    texture.save(MAIN / "assets/iris/iris.png", optimize=True)
    open_eyes.save(MAIN / "res/drawable-nodpi/iris_pixel.png", optimize=True)


if __name__ == "__main__":
    build()
