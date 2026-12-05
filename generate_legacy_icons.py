from pathlib import Path
from PIL import Image, ImageDraw

RES = Path("android/app/src/main/res")
SOURCE = (
    Path.home()
    / "Desktop/Workspace/Daymark/static/images/favicon.png"
)

CHAMPAGNE = "#B99D76"
SIZE = 1024

sizes = {
    "mdpi": 48,
    "hdpi": 72,
    "xhdpi": 96,
    "xxhdpi": 144,
    "xxxhdpi": 192,
}

logo = Image.open(SOURCE).convert("RGBA")

for density, size in sizes.items():
    folder = RES / f"mipmap-{density}"

    for rounded in (False, True):
        image = Image.new("RGBA", (SIZE, SIZE))
        draw = ImageDraw.Draw(image)

        if rounded:
            draw.ellipse(
                (0, 0, SIZE - 1, SIZE - 1),
                fill=CHAMPAGNE,
            )
        else:
            draw.rounded_rectangle(
                (0, 0, SIZE - 1, SIZE - 1),
                radius=220,
                fill=CHAMPAGNE,
            )

        mark = logo.resize(
            (int(SIZE * 0.94), int(SIZE * 0.94)),
            Image.Resampling.LANCZOS,
        )

        offset = (SIZE - mark.width) // 2
        image.alpha_composite(mark, (offset, offset))

        name = (
            "ic_launcher_round.png"
            if rounded else "ic_launcher.png"
        )

        image.resize(
            (size, size),
            Image.Resampling.LANCZOS,
        ).save(folder / name, optimize=True)

        print(f"Generated: {density}/{name}")

print("All legacy icons updated.")