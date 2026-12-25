#!/usr/bin/env python3
"""Generates the bundled texture packs (original, procedurally drawn art) into app/src/main/assets/packs/*.mcpack.
Run from the project root:  python3 tools/gen_packs.py      (needs Pillow: pip install pillow)
Every pack is a normal Minecraft Bedrock resource pack; it only changes how things look on YOUR screen."""
import io, os, random, uuid, zipfile
from PIL import Image, ImageDraw

OUT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "packs")
os.makedirs(OUT, exist_ok=True)

def png(img):
    b = io.BytesIO(); img.save(b, "PNG"); return b.getvalue()

def solid(rgb, size=16, noise=0, seed=1):
    r = random.Random(seed)
    img = Image.new("RGBA", (size, size), rgb + (255,))
    if noise:
        px = img.load()
        for x in range(size):
            for y in range(size):
                d = r.randint(-noise, noise)
                px[x, y] = tuple(max(0, min(255, c + d)) for c in rgb) + (255,)
    return img

def manifest(name, desc, seed):
    return ('{\n  "format_version": 2,\n  "header": {\n    "name": "%s",\n    "description": "%s",\n'
            '    "uuid": "%s",\n    "version": [1, 0, 0],\n    "min_engine_version": [1, 20, 0]\n  },\n'
            '  "modules": [ { "type": "resources", "uuid": "%s", "version": [1, 0, 0] } ]\n}\n') % (
        name, desc, uuid.uuid5(uuid.NAMESPACE_URL, "jcamptyz-pack-h-" + seed),
        uuid.uuid5(uuid.NAMESPACE_URL, "jcamptyz-pack-m-" + seed))

def write_pack(fname, name, desc, files, icon):
    path = os.path.join(OUT, fname + ".mcpack")
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("manifest.json", manifest(name, desc, fname))
        z.writestr("pack_icon.png", png(icon.resize((128, 128), Image.NEAREST)))
        for p, data in files.items():
            z.writestr(p, data)
    print("wrote", path, len(files), "textures")

# ------------------------------------------------------------------ 1. Flat Lite (plain colour blocks, opaque leaves)
def flat_lite():
    colors = {
        "grass_top": (92, 150, 62), "grass_side": (120, 98, 66), "dirt": (121, 85, 58), "stone": (127, 127, 127),
        "cobblestone": (110, 110, 110), "sand": (219, 207, 163), "gravel": (131, 127, 126), "log_oak": (102, 81, 49),
        "log_oak_top": (160, 130, 80), "planks_oak": (162, 130, 78), "leaves_oak": (62, 118, 40),
        "netherrack": (110, 54, 54), "snow": (240, 250, 250), "sandstone_normal": (216, 203, 155),
        "log_spruce": (58, 37, 16), "planks_spruce": (114, 84, 48), "leaves_spruce": (46, 84, 46),
        "log_birch": (216, 215, 210), "planks_birch": (196, 179, 123), "leaves_birch": (80, 130, 50),
    }
    files = {"textures/blocks/%s.png" % k: png(solid(v, noise=3, seed=i)) for i, (k, v) in enumerate(colors.items())}
    icon = solid((92, 150, 62), noise=6)
    write_pack("FlatLite", "Flat Lite", "Plain colour blocks, solid leaves. Lighter on weak phones.", files, icon)

# ------------------------------------------------------------------ 2. Ore Glow (bright ores on dull stone)
def ore(base, spot, seed):
    r = random.Random(seed)
    img = solid(base, noise=8, seed=seed)
    d = ImageDraw.Draw(img)
    for _ in range(5):
        cx, cy = r.randint(2, 13), r.randint(2, 13)
        d.rectangle([cx - 1, cy - 1, cx + 1, cy + 1], fill=spot + (255,))
        d.point((cx, cy), fill=tuple(min(255, c + 60) for c in spot) + (255,))
    return img

def ore_glow():
    ores = {
        "coal_ore": (255, 255, 255), "iron_ore": (255, 160, 80), "gold_ore": (255, 230, 0), "diamond_ore": (0, 255, 255),
        "emerald_ore": (0, 255, 80), "redstone_ore": (255, 30, 30), "lapis_ore": (40, 80, 255), "copper_ore": (255, 120, 40),
        "quartz_ore": (255, 245, 245), "nether_gold_ore": (255, 230, 0),
    }
    files = {}
    for i, (k, c) in enumerate(ores.items()):
        files["textures/blocks/%s.png" % k] = png(ore((70, 70, 70), c, i + 11))
        files["textures/blocks/deepslate/deepslate_%s.png" % k] = png(ore((45, 45, 55), c, i + 31))
    write_pack("OreGlow", "Ore Glow", "Ores with big bright spots so they pop on stone.", files, ore((70, 70, 70), (0, 255, 255), 3))

# ------------------------------------------------------------------ tools (procedural 16x16 sprites)
MAT = {  # bedrock names: wood / gold
    "wood": ((150, 110, 60), (90, 60, 25)), "stone": ((150, 150, 150), (80, 80, 80)), "iron": ((225, 225, 230), (110, 110, 120)),
    "gold": ((255, 215, 40), (150, 110, 0)), "diamond": ((60, 235, 220), (10, 120, 130)), "netherite": ((85, 70, 80), (30, 24, 30)),
}
def tool(kind, fill, edge, handle=(120, 85, 40)):
    img = Image.new("RGBA", (16, 16), (0, 0, 0, 0)); p = img.load()
    def put(x, y, c):
        if 0 <= x < 16 and 0 <= y < 16: p[x, y] = c + (255,)
    n = 6 if kind == "sword" else 10
    for i in range(0, n): put(1 + i, 14 - i, handle)           # handle, bottom-left going up-right
    if kind == "sword":
        for i in range(6, 14): put(1 + i, 14 - i, fill); put(2 + i, 14 - i, fill); put(i, 14 - i, edge)
        for i in range(-2, 3): put(6 + i, 9 + i, edge)          # guard
    elif kind == "pickaxe":
        arc = [(4, 5), (5, 4), (6, 3), (7, 3), (8, 2), (9, 2), (10, 2), (11, 2), (12, 3), (13, 3), (14, 4), (15, 5)]
        for x, y in arc: put(x, y, fill); put(x, y + 1, edge)
        put(10, 4, handle); put(10, 3, fill)
    elif kind == "axe":
        for x in range(8, 14):
            for y in range(1, 7):
                if (x, y) in ((8, 1), (13, 1), (13, 6), (8, 6)): continue
                put(x, y, fill)
        for y in range(2, 6): put(13, y, edge)
        for x in range(9, 13): put(x, 6, edge)
    elif kind == "shovel":
        for x in range(10, 14):
            for y in range(0, 5): put(x, y, fill)
        for y in range(0, 5): put(14, y, edge)
        for x in range(10, 14): put(x, 5, edge)
    elif kind == "hoe":
        for x in range(7, 14): put(x, 3, fill); put(x, 2, edge)
        put(7, 4, fill); put(7, 5, edge); put(10, 4, handle)
    return img

def lerp(a, b, t): return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))

def tool_pack(fname, name, desc, tint):
    files = {}
    for m, (fill, edge) in MAT.items():
        f, e = tint(fill), tint(edge)
        for kind in ("sword", "pickaxe", "axe", "shovel", "hoe"):
            files["textures/items/%s_%s.png" % (m, kind)] = png(tool(kind, f, e))
            if m == "wood": files["textures/items/wooden_%s.png" % kind] = png(tool(kind, f, e))
            if m == "gold": files["textures/items/golden_%s.png" % kind] = png(tool(kind, f, e))
    write_pack(fname, name, desc, files, tool("sword", tint(MAT["diamond"][0]), tint(MAT["diamond"][1])))

NEON = {(150, 110, 60): (255, 140, 0), (90, 60, 25): (160, 70, 0),
        (150, 150, 150): (0, 170, 255), (80, 80, 80): (0, 80, 190),
        (225, 225, 230): (255, 255, 255), (110, 110, 120): (150, 150, 255),
        (255, 215, 40): (255, 240, 0), (150, 110, 0): (200, 130, 0),
        (60, 235, 220): (0, 255, 230), (10, 120, 130): (0, 150, 170),
        (85, 70, 80): (255, 0, 200), (30, 24, 30): (130, 0, 110)}
def neon(c): return NEON.get(tuple(c), tuple(c))
def pastel(c): return lerp(c, (255, 255, 255), 0.45)

# ------------------------------------------------------------------ PvP icons: big, bold single items
def disc(color, ring, glyph=None, size=16):
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0)); d = ImageDraw.Draw(img)
    d.ellipse([1, 1, size - 2, size - 2], fill=ring + (255,)); d.ellipse([3, 3, size - 4, size - 4], fill=color + (255,))
    if glyph == "star": d.polygon([(8, 4), (9, 7), (12, 8), (9, 9), (8, 12), (7, 9), (4, 8), (7, 7)], fill=(255, 255, 255, 255))
    if glyph == "dot": d.ellipse([6, 6, 9, 9], fill=(255, 255, 255, 255))
    return img

def pvp_icons():
    files = {
        "textures/items/totem.png": png(disc((255, 214, 0), (40, 120, 40), "star")),
        "textures/items/apple_golden.png": png(disc((255, 200, 20), (170, 90, 0), "dot")),
        "textures/items/ender_pearl.png": png(disc((30, 160, 140), (10, 60, 70), "dot")),
        "textures/items/arrow.png": png(tool("sword", (230, 230, 230), (120, 120, 120))),
        "textures/items/experience_bottle.png": png(disc((120, 230, 60), (40, 100, 20), "dot")),
    }
    write_pack("PvPIcons", "PvP Icons", "Bold, easy-to-spot totem, golden apple, pearl and XP bottle.", files, disc((255, 214, 0), (40, 120, 40), "star"))

# ------------------------------------------------------------------ Clear Air: transparent particle sheet
def clear_air():
    files = {"textures/particle/particles.png": png(Image.new("RGBA", (128, 128), (0, 0, 0, 0)))}
    write_pack("ClearAir", "Clear Air", "Hides most particles (smoke, sparks, hit puffs). Fewer things to draw = more FPS.",
               files, solid((200, 230, 255)))

# ------------------------------------------------------------------ Clear Glass: glass becomes invisible (but stays solid) so third-person X-ray looks like Freecam
def clear_glass():
    files = {"textures/blocks/glass.png": png(Image.new("RGBA", (16, 16), (0, 0, 0, 0))),
             "textures/blocks/glass_pane_top.png": png(Image.new("RGBA", (16, 16), (0, 0, 0, 0)))}
    write_pack("ClearGlass", "Clear Glass", "Glass is invisible but still solid. Use with ThirdPersonEsp so hidden terrain looks like Freecam.",
               files, solid((200, 230, 255)))

# ------------------------------------------------------------------ Candy Cane: christmas red/white planks + logs (matches the app's theme)
def candy():
    files = {}
    for name in ("planks_oak", "planks_spruce", "planks_birch"):
        img = Image.new("RGBA", (16, 16)); d = ImageDraw.Draw(img)
        for y in range(16):
            for x in range(16):
                d.point((x, y), fill=((220, 40, 50, 255) if ((x + y) // 3) % 2 == 0 else (250, 250, 250, 255)))
        files["textures/blocks/%s.png" % name] = png(img)
    files["textures/blocks/leaves_spruce.png"] = png(solid((20, 110, 50), noise=10, seed=9))
    files["textures/blocks/snow.png"] = png(solid((246, 250, 255), noise=2, seed=2))
    write_pack("CandyCane", "Candy Cane", "Christmas look: red and white planks, deep green spruce leaves.", files, files and Image.open(io.BytesIO(files["textures/blocks/planks_oak.png"])))

# ------------------------------------------------------------------ Quick Transfer: tap a slot to move the whole stack (UI pack)
def quick_transfer():
    """JSON-UI pack. Edits Minecraft's own slot button (ui/ui_common.json) with the non-destructive `modifications`
    system, so only three button mappings change and everything else in the UI stays vanilla:
      tap / click / Enter  -> button.container_auto_place      (shift-click: whole stack to the other container)
      right-click / hold   -> button.container_auto_place_one  (one item at a time)
    Crafting-grid slots use a different prototype (no_coalesce_container_slot_button) and are left alone."""
    def swap(frm, old_to, new_to, mtype="pressed"):
        return {"array_name": "button_mappings", "operation": "replace",
                "where": {"from_button_id": frm, "to_button_id": old_to, "mapping_type": mtype},
                "value": {"from_button_id": frm, "to_button_id": new_to, "mapping_type": mtype}}
    ui = {"namespace": "common",
          "container_slot_button_prototype": {"modifications": [
              swap("button.menu_select", "button.container_take_all_place_all", "button.container_auto_place"),
              swap("button.menu_ok", "button.container_take_all_place_all", "button.container_auto_place"),
              swap("button.menu_secondary_select", "button.container_take_half_place_one", "button.container_auto_place_one"),
          ]}}
    import json
    icon = Image.new("RGBA", (16, 16), (60, 60, 70, 255)); d = ImageDraw.Draw(icon)
    d.rectangle([0, 0, 15, 15], outline=(140, 140, 150, 255))
    d.line([(3, 5), (12, 5)], fill=(120, 230, 120, 255)); d.polygon([(12, 3), (14, 5), (12, 7)], fill=(120, 230, 120, 255))
    d.line([(3, 10), (12, 10)], fill=(255, 200, 80, 255)); d.polygon([(4, 8), (2, 10), (4, 12)], fill=(255, 200, 80, 255))
    write_pack("QuickTransfer", "Quick Transfer", "Tap a slot to move the whole stack to the other container. Right-click or hold moves one item.",
               {"ui/ui_common.json": json.dumps(ui, indent=2).encode()}, icon)

# ------------------------------------------------------------------ Smooth Blocks: clean, noise-free stone / deepslate / dirt... + solid leaves
def smooth(rgb, size=16):
    """Flat colour with a very soft top-to-bottom shade and a faint darker rim, so blocks stay readable but have no grain."""
    img = Image.new("RGBA", (size, size)); px = img.load()
    for y in range(size):
        k = 3 - 6 * y / (size - 1)                       # +3 at the top, -3 at the bottom
        for x in range(size):
            edge = -6 if x in (0, size - 1) or y in (0, size - 1) else 0
            px[x, y] = tuple(max(0, min(255, int(c + k + edge))) for c in rgb) + (255,)
    return img

def smooth_blocks():
    ds = {  # deepslate family (the Bedrock folder is textures/blocks/deepslate/)
        "deepslate": (56, 56, 64), "deepslate_top": (60, 60, 68), "cobbled_deepslate": (63, 63, 71),
        "polished_deepslate": (66, 66, 74), "deepslate_bricks": (60, 60, 68), "cracked_deepslate_bricks": (58, 58, 66),
        "deepslate_tiles": (54, 54, 62), "cracked_deepslate_tiles": (52, 52, 60), "chiseled_deepslate": (62, 62, 70),
    }
    blocks = {
        "stone": (125, 125, 125), "cobblestone": (108, 108, 108), "dirt": (121, 85, 58), "coarse_dirt": (112, 78, 54),
        "sand": (219, 207, 163), "red_sand": (190, 102, 33), "gravel": (131, 127, 126), "netherrack": (110, 54, 54),
        "end_stone": (221, 223, 165), "bedrock": (60, 60, 60), "obsidian": (21, 18, 30), "tuff": (108, 109, 102),
        "calcite": (223, 224, 220), "blackstone": (42, 36, 41), "blackstone_top": (44, 38, 43), "smooth_basalt": (72, 72, 78),
        "basalt_side": (73, 73, 78), "basalt_top": (80, 81, 86), "soul_sand": (81, 62, 50), "soul_soil": (75, 57, 46),
        "stone_andesite": (136, 136, 137), "stone_diorite": (190, 190, 190), "stone_granite": (149, 103, 85),
        "mud": (60, 57, 61), "clay": (160, 166, 179), "snow": (240, 250, 250), "grass_top": (150, 150, 150),
        "sandstone_normal": (216, 203, 155), "planks_oak": (162, 130, 78), "planks_spruce": (114, 84, 48),
        "planks_birch": (196, 179, 123),
    }
    leaves = {"leaves_oak": (62, 118, 40), "leaves_spruce": (46, 84, 46), "leaves_birch": (80, 130, 50),
              "leaves_jungle": (48, 120, 30), "leaves_acacia": (70, 125, 40), "leaves_big_oak": (52, 104, 34)}
    files = {}
    for k, v in ds.items():
        files["textures/blocks/deepslate/%s.png" % k] = png(smooth(v))
    for k, v in {**blocks, **leaves}.items():
        files["textures/blocks/%s.png" % k] = png(smooth(v))
    write_pack("SmoothBlocks", "Smooth Blocks", "Smooth, grain-free stone, deepslate, dirt and more with solid leaves. Clean and light on the GPU.",
               files, smooth(ds["deepslate"]))

if __name__ == "__main__":
    flat_lite(); smooth_blocks(); ore_glow()
    tool_pack("NeonTools", "Neon Tools", "Swords and tools in bright neon colours by material.", neon)
    tool_pack("PastelTools", "Pastel Tools", "Swords and tools in soft pastel colours by material.", pastel)
    pvp_icons(); clear_air(); clear_glass(); candy(); quick_transfer()
