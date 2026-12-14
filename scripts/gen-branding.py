"""Generate AirMirror brand assets: logo, Android launcher icons, social preview.

Two styles:
  * furry (default when branding/logo-3d-furry-master.png exists): the approved
    3D plush render, background removed, used for every shipped icon.
  * flat (`--flat`): the original geometric two-screen mark drawn in code, kept
    as a deterministic fallback for machines without the raster master.

Requires Pillow (dev-machine only; not an app dependency).
"""
import io
import os
import struct
import sys

from PIL import Image, ImageChops, ImageDraw, ImageFont

BG = (11, 31, 58, 255)          # Theme.BACKGROUND #0B1F3A
SURFACE = (18, 49, 79, 255)     # Theme.SURFACE #12314F
ACCENT = (23, 195, 178, 255)    # Theme.ACCENT #17C3B2
WHITE = (255, 255, 255, 255)
PLATE = (237, 237, 237, 255)    # 3D 渲染稿的浅灰摄影棚底色 #EDEDED

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BRAND = os.path.join(ROOT, "branding")
RES = os.path.join(ROOT, "app", "src", "main", "res")
PC_RES = os.path.join(ROOT, "pc-client", "src", "main", "resources")
# 用系统的 WINDIR 推导字体目录，避免把某个机器的盘符写死在仓里
FONT_DIR = os.path.join(os.environ.get("WINDIR", ""), "Fonts")
FONT_BOLD = os.path.join(FONT_DIR, "msyhbd.ttc")
FONT_REGULAR = os.path.join(FONT_DIR, "msyh.ttc")

FURRY_MASTER = os.path.join(BRAND, "logo-3d-furry-master.png")
USE_FURRY = ("--flat" not in sys.argv) and os.path.exists(FURRY_MASTER)
_furry_cache = {}


def furry_tile(size: int, margin: float = 0.04) -> Image.Image:
    """毛发母版 → 透明底方形图标；先按 alpha 裁边，再等比缩放进画布。"""
    key = (size, round(margin, 3))
    if key in _furry_cache:
        return _furry_cache[key]
    image = Image.open(FURRY_MASTER).convert("RGBA")
    bbox = image.getchannel("A").getbbox() or (0, 0, image.width, image.height)
    image = image.crop(bbox)
    side = max(image.size)
    square = Image.new("RGBA", (side, side), (0, 0, 0, 0))
    square.paste(image, ((side - image.width) // 2, (side - image.height) // 2), image)
    inner = max(1, int(size * (1 - 2 * margin)))
    square = square.resize((inner, inner), Image.LANCZOS)
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    offset = (size - inner) // 2
    canvas.paste(square, (offset, offset), square)
    _furry_cache[key] = canvas
    return canvas


def _screen_boxes(tile: Image.Image) -> list:
    """在毛发图标里找两块屏幕：按亮度做连通域，取面积最大的两块。

    主题图标（Android 13+）会被系统整体着色，只剩一层 alpha。若直接拿外轮廓，
    就是一坨无细节的圆角方块；把这两块屏幕挖掉，着色后仍能看出双屏结构。
    """
    alpha = tile.getchannel("A").load()
    lum = tile.convert("L").load()
    w, h = tile.size
    mask = bytearray(w * h)
    for y in range(h):
        for x in range(w):
            if alpha[x, y] > 200 and lum[x, y] >= 165:
                mask[y * w + x] = 1
    seen = bytearray(w * h)
    boxes = []
    for y in range(h):
        for x in range(w):
            idx = y * w + x
            if not mask[idx] or seen[idx]:
                continue
            stack = [(x, y)]
            seen[idx] = 1
            area = 0
            min_x = max_x = x
            min_y = max_y = y
            while stack:
                cx, cy = stack.pop()
                area += 1
                min_x, max_x = min(min_x, cx), max(max_x, cx)
                min_y, max_y = min(min_y, cy), max(max_y, cy)
                for nx, ny in ((cx + 1, cy), (cx - 1, cy), (cx, cy + 1), (cx, cy - 1)):
                    if 0 <= nx < w and 0 <= ny < h:
                        nidx = ny * w + nx
                        if mask[nidx] and not seen[nidx]:
                            seen[nidx] = 1
                            stack.append((nx, ny))
            if area >= 40:
                boxes.append((area, (min_x, min_y, max_x, max_y)))
    boxes.sort(reverse=True)
    return [box for _, box in boxes[:2]]


def furry_adaptive(size_px: int, mono: bool = False) -> Image.Image:
    """自适应图标图层：108dp 画布里放 72dp 主体，四周留系统裁切余量。"""
    canvas = Image.new("RGBA", (size_px, size_px), (0, 0, 0, 0))
    inner = int(size_px * 72 / 108)
    tile = furry_tile(inner, margin=0.0)
    if mono:
        silhouette_alpha = tile.getchannel("A").copy()
        screens = _screen_boxes(tile)
        if len(screens) >= 2:
            draw = ImageDraw.Draw(silhouette_alpha)
            for box in screens:
                grow = max(1, int(inner * 0.008))
                draw.rounded_rectangle(
                    (box[0] - grow, box[1] - grow, box[2] + grow, box[3] + grow),
                    radius=max(2, int(min(box[2] - box[0], box[3] - box[1]) * 0.16)),
                    fill=0,
                )
        else:
            # 检测失败时退回亮度挖空，至少不会退化成纯实心
            holes = tile.convert("L").point(lambda v: 255 if v >= 200 else 0)
            silhouette_alpha = ImageChops.subtract(silhouette_alpha, holes)
        white = Image.new("RGBA", tile.size, (255, 255, 255, 255))
        white.putalpha(silhouette_alpha)
        tile = white
    offset = (size_px - inner) // 2
    canvas.paste(tile, (offset, offset), tile)
    return canvas


def logo(size: int) -> Image.Image:
    if USE_FURRY:
        return furry_tile(size)
    image = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    draw = ImageDraw.Draw(image)
    stroke = max(2, int(size * 0.035))
    draw.rounded_rectangle([0, 0, size - 1, size - 1], radius=int(size * 0.22), fill=BG)
    # left screen (source, accent) / right screen (target, white)
    draw.rounded_rectangle(
        [size * 0.16, size * 0.30, size * 0.46, size * 0.60],
        radius=int(size * 0.03), outline=ACCENT, width=stroke,
    )
    draw.rounded_rectangle(
        [size * 0.54, size * 0.40, size * 0.84, size * 0.70],
        radius=int(size * 0.03), outline=WHITE, width=stroke,
    )
    # mirror arrow between the two screens
    mid_y = size * 0.50
    draw.line([size * 0.47, mid_y, size * 0.53, mid_y], fill=ACCENT, width=stroke)
    draw.line([size * 0.505, mid_y - stroke * 1.6, size * 0.53, mid_y], fill=ACCENT, width=stroke)
    draw.line([size * 0.505, mid_y + stroke * 1.6, size * 0.53, mid_y], fill=ACCENT, width=stroke)
    return image


def paste_mark(image: Image.Image, mark: Image.Image, xy, plate: bool = False) -> None:
    """把图标贴到深色版面上；毛发版先垫一块浅灰圆角板，避免深蓝融进深蓝背景。"""
    x, y = xy
    if plate:
        pad = max(6, mark.width // 12)
        radius = max(10, int(mark.width * 0.18))
        draw = ImageDraw.Draw(image)
        draw.rounded_rectangle(
            [x - pad, y - pad, x + mark.width + pad, y + mark.height + pad],
            radius=radius, fill=PLATE[:3],
        )
    image.paste(mark, (x, y), mark)


SVG = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 512 512" width="512" height="512">
  <rect width="512" height="512" rx="112" fill="#0B1F3A"/>
  <rect x="82" y="154" width="154" height="154" rx="15" fill="none" stroke="#17C3B2" stroke-width="18"/>
  <rect x="276" y="205" width="154" height="154" rx="15" fill="none" stroke="#FFFFFF" stroke-width="18"/>
  <line x1="241" y1="256" x2="271" y2="256" stroke="#17C3B2" stroke-width="18"/>
  <polyline points="259,239 273,256 259,273" fill="none" stroke="#17C3B2" stroke-width="18"
            stroke-linecap="round" stroke-linejoin="round"/>
</svg>
"""

ADAPTIVE_ICON_XML = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background" />
    <foreground android:drawable="@mipmap/ic_launcher_foreground" />
    <monochrome android:drawable="@mipmap/ic_launcher_monochrome" />
</adaptive-icon>
"""


def social_preview() -> Image.Image:
    width, height = 1280, 640
    image = Image.new("RGB", (width, height), BG[:3])
    draw = ImageDraw.Draw(image)
    # vertical gradient: BACKGROUND -> SURFACE
    for y in range(height):
        t = y / (height - 1)
        color = tuple(int(BG[i] + (SURFACE[i] - BG[i]) * t) for i in range(3))
        draw.line([(0, y), (width, y)], fill=color)
    paste_mark(image, logo(384), (88, 128), plate=USE_FURRY)
    draw.text((540, 168), "AirMirror", font=ImageFont.truetype(FONT_BOLD, 104), fill=WHITE)
    draw.text((544, 304), "局域网投屏接收端", font=ImageFont.truetype(FONT_BOLD, 52), fill=ACCENT)
    draw.text(
        (546, 400),
        "Android 5.1+ · 免费 · 开源 · 无需账号",
        font=ImageFont.truetype(FONT_REGULAR, 34),
        fill=(230, 240, 255),
    )
    draw.line([(546, 486), (1180, 486)], fill=ACCENT, width=3)
    draw.text(
        (546, 506),
        "DLNA 推送 · 投屏码配对 · 浏览器上传 · 端到端加密",
        font=ImageFont.truetype(FONT_REGULAR, 26),
        fill=(150, 205, 220),
    )
    return image


def installer_welcome() -> Image.Image:
    """NSIS 欢迎/完成页左侧大图（MUI_WELCOMEFINISHPAGE_BITMAP 164×314）。"""
    width, height = 164, 314
    image = Image.new("RGB", (width, height), BG[:3])
    draw = ImageDraw.Draw(image)
    for y in range(height):
        t = y / (height - 1)
        color = tuple(int(BG[i] + (SURFACE[i] - BG[i]) * t) for i in range(3))
        draw.line([(0, y), (width, y)], fill=color)
    paste_mark(image, logo(108), (28, 42), plate=USE_FURRY)
    draw.text((20, 180), "AirMirror", font=ImageFont.truetype(FONT_BOLD, 26), fill=WHITE)
    draw.line([(22, 214), (142, 214)], fill=ACCENT, width=3)
    draw.text((22, 226), "局域网投屏", font=ImageFont.truetype(FONT_REGULAR, 16), fill=(230, 240, 255))
    draw.text((22, 250), "PC 接收端", font=ImageFont.truetype(FONT_REGULAR, 16), fill=(150, 205, 220))
    return image


def installer_header() -> Image.Image:
    """NSIS 内页右上角横条（MUI_HEADERIMAGE_BITMAP 150×57）。"""
    width, height = 150, 57
    image = Image.new("RGB", (width, height), SURFACE[:3])
    draw = ImageDraw.Draw(image)
    draw.line([(0, height - 3), (width, height - 3)], fill=ACCENT, width=3)
    paste_mark(image, logo(38), (10, 9), plate=USE_FURRY)
    draw.text((58, 20), "AirMirror PC", font=ImageFont.truetype(FONT_BOLD, 14), fill=WHITE)
    return image


def flat_logo(size: int) -> Image.Image:
    """与平面版同构图的矢量风格图标，仅用于 ICO 的 16/24/32 小尺寸。"""
    if not USE_FURRY:
        return logo(size)
    saved = globals()["USE_FURRY"]
    globals()["USE_FURRY"] = False
    try:
        return logo(size)
    finally:
        globals()["USE_FURRY"] = saved


def _dib(image: Image.Image) -> bytes:
    """32bpp 自下而上的 BMP 像素块 + 1bpp AND 掩码，兼容 NSIS / 老版 Windows 的 ICO 解析。"""
    image = image.convert("RGBA")
    width, height = image.size
    pixels = image.load()
    xor = bytearray()
    for y in range(height - 1, -1, -1):
        for x in range(width):
            r, g, b, a = pixels[x, y]
            xor += bytes((b, g, r, a))
    mask_stride = ((width + 31) // 32) * 4
    mask = bytearray()
    for y in range(height - 1, -1, -1):
        row = bytearray(mask_stride)
        for x in range(width):
            if pixels[x, y][3] < 128:
                row[x // 8] |= 0x80 >> (x % 8)
        mask += row
    header = struct.pack(
        "<IiiHHIIiiII", 40, width, height * 2, 1, 32, 0, len(xor) + len(mask), 0, 0, 0, 0,
    )
    return header + bytes(xor) + bytes(mask)


def write_ico(path: str, entries) -> None:
    """手写 ICO 容器：每个尺寸放各自的 BMP 帧，避免 Pillow 用单一源图重采样。"""
    frames = [(size, _dib(image)) for size, image in sorted(entries.items())]
    offset = 6 + 16 * len(frames)
    header = struct.pack("<HHH", 0, 1, len(frames))
    directory = b""
    payload = b""
    for size, blob in frames:
        directory += struct.pack(
            "<BBBBHHII", size % 256, size % 256, 0, 0, 1, 32, len(blob), offset,
        )
        offset += len(blob)
        payload += blob
    with open(path, "wb") as f:
        f.write(header + directory + payload)


def main():
    os.makedirs(BRAND, exist_ok=True)
    with open(os.path.join(BRAND, "logo.svg"), "w", encoding="utf-8") as f:
        f.write(SVG)
    for size in (512, 192, 48):
        logo(size).save(os.path.join(BRAND, "logo-%d.png" % size))
    if USE_FURRY:
        # 16/24/32 用同构图的清晰版（毛发在这些尺寸会糊成一团），48 起用毛发版。
        write_ico(
            os.path.join(BRAND, "logo.ico"),
            {
                16: flat_logo(16),
                24: flat_logo(24),
                32: flat_logo(32),
                48: logo(48),
                64: logo(64),
                128: logo(128),
                256: logo(256),
            },
        )
    else:
        logo(256).save(
            os.path.join(BRAND, "logo.ico"),
            sizes=[(16, 16), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)],
        )
    social_preview().save(os.path.join(BRAND, "social-preview-1280x640.png"))
    # NSIS 品牌化安装界面素材（24 位 BMP，NSIS 只认无 alpha 的位图）
    installer_welcome().save(os.path.join(BRAND, "installer-welcome.bmp"))
    installer_header().save(os.path.join(BRAND, "installer-header.bmp"))

    # Android launcher icons: legacy PNGs for API 22-25, adaptive layers for API 26+.
    for density, px in {
        "mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192,
    }.items():
        folder = os.path.join(RES, "mipmap-%s" % density)
        os.makedirs(folder, exist_ok=True)
        if USE_FURRY:
            logo(px).save(os.path.join(folder, "ic_launcher.png"))
            logo(px).save(os.path.join(folder, "ic_launcher_round.png"))
            # 108dp 自适应图层：mdpi 108 → xxxhdpi 432
            adaptive_px = px * 108 // 48
            furry_adaptive(adaptive_px).save(os.path.join(folder, "ic_launcher_foreground.png"))
            furry_adaptive(adaptive_px, mono=True).save(
                os.path.join(folder, "ic_launcher_monochrome.png"))
        else:
            logo(px).save(os.path.join(folder, "ic_launcher.png"))
            logo(px).save(os.path.join(folder, "ic_launcher_round.png"))

    anydpi_dir = os.path.join(RES, "mipmap-anydpi-v26")
    os.makedirs(anydpi_dir, exist_ok=True)
    for name in ("ic_launcher.xml", "ic_launcher_round.xml"):
        with open(os.path.join(anydpi_dir, name), "w", encoding="utf-8") as f:
            f.write(ADAPTIVE_ICON_XML)

    # 旧的矢量前景/单色层只服务平面版；毛发版改用 mipmap 位图，避免同名资源打架。
    for stale in ("ic_launcher_foreground.xml", "ic_launcher_monochrome.xml"):
        path = os.path.join(RES, "drawable", stale)
        if USE_FURRY and os.path.exists(path):
            os.remove(path)

    # App 内品牌标记（AboutActivity 24dp）与 PC 窗口图标共用同一张毛发图。
    nodpi = os.path.join(RES, "drawable-nodpi")
    os.makedirs(nodpi, exist_ok=True)
    furry_tile(256).save(os.path.join(nodpi, "brand_mark_furry.png"))
    asset_dir = os.path.join(PC_RES, "assets")
    os.makedirs(asset_dir, exist_ok=True)
    logo(192).save(os.path.join(asset_dir, "logo-192.png"))
    print("branding written:", BRAND, "style=", "furry" if USE_FURRY else "flat")


if __name__ == "__main__":
    main()
