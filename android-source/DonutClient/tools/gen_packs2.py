#!/usr/bin/env python3
"""20 more bundled texture packs (CPvP + Donut themed). Original, procedurally drawn art; every pack only changes how things
look on YOUR screen. Run from the project root:  python3 tools/gen_packs2.py   (needs Pillow). Reuses helpers from gen_packs.py."""
import os, random, sys
sys.path.insert(0, os.path.dirname(__file__))
from PIL import Image, ImageDraw
from gen_packs import png, solid, write_pack, smooth, lerp

CLEAR = lambda w, h: Image.new("RGBA", (w, h), (0, 0, 0, 0))

# ======================================================================= CPvP
def low_fire():
    """Fire (in the world and the on-screen overlay) shrinks to a thin strip at the bottom so it never blocks your view."""
    files = {}
    for n in (0, 1):
        sheet = CLEAR(16, 512); px = sheet.load(); r = random.Random(40 + n)
        for f in range(32):
            for y in range(11, 16):                  # only the bottom 5 rows of every 16px frame
                for x in range(16):
                    if r.random() < 0.78 - (15 - y) * 0.09:
                        px[x, f * 16 + y] = (255, r.randint(90, 190), 20, 235)
        files["textures/blocks/fire_%d.png" % n] = png(sheet)
    icon = solid((255, 140, 20), noise=30)
    write_pack("LowFire", "Low Fire", "Fire on you and the screen is only a thin strip at the bottom, so you can still see to fight.", files, icon)

def no_pumpkin_blur():
    write_pack("NoPumpkinBlur", "No Pumpkin Blur", "Wearing a carved pumpkin no longer covers your screen.",
               {"textures/misc/pumpkinblur.png": png(CLEAR(256, 256))}, solid((230, 130, 20)))

def no_vignette():
    write_pack("NoVignette", "No Vignette", "Removes the dark screen edges for a clearer, brighter view.",
               {"textures/misc/vignette.png": png(CLEAR(256, 256))}, solid((40, 40, 50)))

CRYSTALS = {"CrystalPink": ("Crystal Pink", (255, 60, 190)), "CrystalCyan": ("Crystal Cyan", (0, 235, 255)),
            "CrystalLime": ("Crystal Lime", (120, 255, 40)), "CrystalRed": ("Crystal Red", (255, 40, 40))}
def crystal(fname):
    title, col = CRYSTALS[fname]
    img = solid(col, size=64, noise=14, seed=7).crop((0, 0, 64, 32))
    write_pack(fname, title, "End crystals are one bright %s colour, easy to spot at any distance." % title.split()[1].lower(),
               {"textures/entity/endercrystal/endercrystal.png": png(img)}, solid(col, noise=10))

def obsidian_pop():
    files = {"textures/blocks/obsidian.png": png(solid((95, 35, 170), noise=14, seed=3)),
             "textures/blocks/bedrock.png": png(solid((185, 185, 195), noise=16, seed=4)),
             "textures/blocks/crying_obsidian.png": png(solid((140, 40, 220), noise=18, seed=5))}
    write_pack("ObsidianPop", "Obsidian Pop", "Bright purple obsidian and light bedrock so crystal bases are easy to read.",
               files, solid((95, 35, 170), noise=14, seed=3))

ARMOR = ("chain", "iron", "gold", "diamond", "netherite")
def armor_pack(fname, title, desc, cols):
    files = {}
    for i, m in enumerate(ARMOR):
        img = solid(cols[m], size=64, noise=10, seed=60 + i).crop((0, 0, 64, 32))
        for layer in (1, 2): files["textures/models/armor/%s_%d.png" % (m, layer)] = png(img)
    write_pack(fname, title, desc, files, solid(cols["diamond"], noise=8))

NEON_A = {"chain": (200, 200, 255), "iron": (255, 255, 255), "gold": (255, 240, 0), "diamond": (0, 255, 230), "netherite": (255, 0, 200)}
PAST_A = {k: lerp(v, (255, 255, 255), 0.5) for k, v in NEON_A.items()}

def glint(fname, title, col):
    img = CLEAR(64, 64); d = ImageDraw.Draw(img)
    for k in range(-64, 64, 12):
        d.line([(k, 0), (k + 64, 64)], fill=col + (200,), width=4)
        d.line([(k + 6, 0), (k + 70, 64)], fill=lerp(col, (255, 255, 255), 0.5) + (110,), width=2)
    files = {"textures/misc/enchanted_item_glint.png": png(img), "textures/misc/enchanted_actor_glint.png": png(img)}
    write_pack(fname, title, "Enchanted gear shimmers in %s so you can see who is geared at a glance." % title.split()[1].lower(), files, solid(col, noise=12))

# ======================================================================= Donut
def donut_theme():
    files = {"textures/blocks/dirt.png": png(solid((96, 54, 30), noise=7, seed=21)),
             "textures/blocks/coarse_dirt.png": png(solid((84, 46, 26), noise=7, seed=22)),
             "textures/blocks/sand.png": png(solid((246, 226, 190), noise=5, seed=23)),
             "textures/blocks/stone.png": png(solid((214, 170, 112), noise=6, seed=24)),
             "textures/blocks/planks_oak.png": png(solid((226, 168, 82), noise=6, seed=25)),
             "textures/blocks/gravel.png": png(solid((186, 140, 96), noise=14, seed=26))}
    write_pack("DonutTheme", "Donut Theme", "A bakery look: chocolate dirt, glaze sand, biscuit stone and golden dough planks.", files, solid((226, 168, 82), noise=8))

def donut_pink():
    cols = {"stone": (255, 170, 205), "cobblestone": (240, 140, 185), "sand": (255, 220, 235), "netherrack": (200, 80, 130),
            "planks_oak": (255, 190, 215), "planks_spruce": (235, 150, 190), "planks_birch": (255, 210, 225), "gravel": (230, 170, 195)}
    files = {"textures/blocks/%s.png" % k: png(smooth(v)) for k, v in cols.items()}
    files["textures/blocks/deepslate/deepslate.png"] = png(smooth((190, 100, 150)))
    files["textures/blocks/deepslate/deepslate_top.png"] = png(smooth((196, 106, 156)))
    write_pack("DonutPink", "Donut Pink", "Strawberry-frosting pink stone, sand and planks. Smooth and soft.", files, smooth((255, 170, 205)))

def donut_dark():
    cols = {"stone": (92, 62, 44), "cobblestone": (80, 54, 38), "dirt": (62, 38, 24), "netherrack": (70, 34, 30),
            "planks_oak": (112, 72, 40), "planks_spruce": (86, 54, 32), "gravel": (88, 70, 60), "sand": (150, 120, 84)}
    files = {"textures/blocks/%s.png" % k: png(smooth(v)) for k, v in cols.items()}
    for k, v in {"deepslate": (46, 30, 24), "deepslate_top": (50, 33, 26), "cobbled_deepslate": (52, 35, 28)}.items():
        files["textures/blocks/deepslate/%s.png" % k] = png(smooth(v))
    write_pack("DonutDark", "Donut Dark", "Dark chocolate stone and deepslate. Easy on the eyes at night.", files, smooth((92, 62, 44)))

def sprinkle_leaves():
    def leaf(seed):
        r = random.Random(seed); img = solid((70, 140, 60), noise=6, seed=seed); px = img.load()
        for _ in range(26):
            px[r.randint(0, 15), r.randint(0, 15)] = r.choice([(255, 80, 150, 255), (255, 255, 255, 255), (255, 210, 60, 255), (90, 200, 255, 255)])
        return img
    names = ["leaves_oak", "leaves_spruce", "leaves_birch", "leaves_jungle", "leaves_acacia", "leaves_big_oak"]
    files = {"textures/blocks/%s.png" % n: png(leaf(i + 80)) for i, n in enumerate(names)}
    write_pack("SprinkleLeaves", "Sprinkle Leaves", "Solid leaves covered in colourful sprinkles. Opaque, so lighter on the GPU too.", files, leaf(80))

def gem(col, edge, shape):
    img = CLEAR(16, 16); d = ImageDraw.Draw(img)
    if shape == "diamond":
        d.polygon([(8, 1), (14, 6), (8, 15), (2, 6)], fill=col + (255,), outline=edge + (255,)); d.line([(2, 6), (14, 6)], fill=edge + (255,))
    elif shape == "emerald":
        d.polygon([(5, 2), (11, 2), (14, 8), (11, 14), (5, 14), (2, 8)], fill=col + (255,), outline=edge + (255,))
    elif shape == "ingot":
        d.polygon([(3, 6), (12, 6), (14, 10), (5, 10)], fill=col + (255,), outline=edge + (255,)); d.polygon([(5, 10), (14, 10), (14, 12), (5, 12)], fill=edge + (255,))
    else:
        d.ellipse([5, 5, 10, 10], fill=col + (255,), outline=edge + (255,))
    return img

def valuables_pop():
    items = {"diamond": ((0, 255, 255), (0, 120, 160), "diamond"), "emerald": ((0, 255, 90), (0, 120, 40), "emerald"),
             "gold_ingot": ((255, 230, 0), (160, 110, 0), "ingot"), "iron_ingot": ((240, 240, 245), (120, 120, 130), "ingot"),
             "copper_ingot": ((255, 140, 70), (150, 70, 30), "ingot"), "netherite_ingot": ((255, 60, 210), (110, 0, 90), "ingot"),
             "gold_nugget": ((255, 230, 0), (160, 110, 0), "nugget"), "iron_nugget": ((240, 240, 245), (120, 120, 130), "nugget")}
    files = {"textures/items/%s.png" % k: png(gem(*v)) for k, v in items.items()}
    write_pack("ValuablesPop", "Valuables Pop", "Diamonds, emeralds, ingots and nuggets in bold colours. Easy to spot in chests and on the ground.",
               files, gem(*items["diamond"]))

def spawner_glow():
    img = solid((15, 20, 30), noise=6, seed=5); d = ImageDraw.Draw(img)
    for k in range(0, 16, 4):
        d.line([(k, 0), (k, 15)], fill=(0, 255, 220, 255)); d.line([(0, k), (15, k)], fill=(0, 255, 220, 255))
    d.rectangle([0, 0, 15, 15], outline=(255, 255, 255, 255))
    write_pack("SpawnerGlow", "Spawner Glow", "Spawner cages in bright cyan so a spawner room is obvious next to ordinary stone.",
               {"textures/blocks/mob_spawner.png": png(img)}, img)

def sweet_planks():
    def stripes(a, b, w):
        img = Image.new("RGBA", (16, 16)); d = ImageDraw.Draw(img)
        for y in range(16): d.line([(0, y), (15, y)], fill=(a if (y // w) % 2 == 0 else b) + (255,))
        return img
    files = {"textures/blocks/planks_oak.png": png(stripes((255, 175, 205), (255, 245, 250), 2)),
             "textures/blocks/planks_spruce.png": png(stripes((120, 70, 40), (230, 190, 140), 2)),
             "textures/blocks/planks_birch.png": png(stripes((255, 215, 90), (255, 250, 220), 2))}
    write_pack("SweetPlanks", "Sweet Planks", "Planks striped like frosting: pink, chocolate and vanilla.", files, stripes((255, 175, 205), (255, 245, 250), 2))

if __name__ == "__main__":
    low_fire(); no_pumpkin_blur(); no_vignette()
    for k in CRYSTALS: crystal(k)
    obsidian_pop()
    armor_pack("NeonArmor", "Neon Armor", "Armor in bright neon colours per material. Easy to read gear in a fight.", NEON_A)
    armor_pack("PastelArmor", "Pastel Armor", "Armor in soft pastel colours per material.", PAST_A)
    glint("GlintBlue", "Glint Blue", (60, 140, 255)); glint("GlintPink", "Glint Pink", (255, 80, 200)); glint("GlintRed", "Glint Red", (255, 50, 50))
    donut_theme(); donut_pink(); donut_dark(); sprinkle_leaves(); valuables_pop(); spawner_glow(); sweet_planks()
