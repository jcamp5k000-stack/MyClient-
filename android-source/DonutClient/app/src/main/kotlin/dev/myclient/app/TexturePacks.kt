package dev.myclient.app

import android.content.Context
import java.io.File

/**
 * Texture packs that ship inside the APK (the assets/packs folder, made by tools/gen_packs.py).
 * Tapping Install hands the pack to Minecraft, which imports it; then activate it in
 * Settings > Global Resources. Packs only change how things look on YOUR screen.
 */
object TexturePacks {
    class Info(val file: String, val title: String, val blurb: String)

    val all = listOf(
        Info("SmoothBlocks.mcpack", "Smooth Blocks", "Smooth, grain-free stone, deepslate, dirt, sand, netherrack and more, with solid leaves. Clean look and lighter on the GPU."),
        Info("FlatLite.mcpack", "Flat Lite", "Plain colour blocks and solid leaves. Lightest on the GPU - best for weak phones."),
        Info("ClearGlass.mcpack", "Clear Glass", "Glass turns invisible but stays solid. Install it for ThirdPersonEsp: the hidden world then looks like Freecam, without falling."),
        Info("ClearAir.mcpack", "Clear Air", "Hides most particles (smoke, sparks, hit puffs). Pairs with the FpsBoost module."),
        Info("OreGlow.mcpack", "Ore Glow", "Ores with big bright spots so they stand out against stone and deepslate."),
        Info("NeonTools.mcpack", "Neon Tools", "Swords, pickaxes, axes, shovels and hoes in neon colours per material."),
        Info("PastelTools.mcpack", "Pastel Tools", "The same tools in soft pastel colours."),
        Info("PvPIcons.mcpack", "PvP Icons", "Bold totem, golden apple, ender pearl and XP bottle that are easy to spot in a fight."),
        Info("QuickTransfer.mcpack", "Quick Transfer", "Tap a slot in your inventory or a chest and the whole stack jumps to the other side. Right-click or hold moves one item. Turn it off in Global Resources if you want normal pick-up back."),
        Info("CandyCane.mcpack", "Candy Cane", "Christmas look: red and white planks, deep green spruce leaves."),

        // ---- CPvP ----
        Info("LowFire.mcpack", "Low Fire", "Fire on you and on the screen shrinks to a thin strip at the bottom, so you can still see while burning."),
        Info("NoPumpkinBlur.mcpack", "No Pumpkin Blur", "Wearing a carved pumpkin no longer covers your screen."),
        Info("NoVignette.mcpack", "No Vignette", "Removes the dark screen edges for a clearer, brighter view."),
        Info("CrystalPink.mcpack", "Crystal Pink", "End crystals in one bold pink colour, easy to spot at any distance."),
        Info("CrystalCyan.mcpack", "Crystal Cyan", "End crystals in one bold cyan colour."),
        Info("CrystalLime.mcpack", "Crystal Lime", "End crystals in one bold lime colour."),
        Info("CrystalRed.mcpack", "Crystal Red", "End crystals in one bold red colour."),
        Info("ObsidianPop.mcpack", "Obsidian Pop", "Bright purple obsidian and light bedrock, so crystal bases are easy to read."),
        Info("NeonArmor.mcpack", "Neon Armor", "Armor in bright neon colours per material."),
        Info("PastelArmor.mcpack", "Pastel Armor", "Armor in soft pastel colours per material."),
        Info("GlintBlue.mcpack", "Glint Blue", "Enchanted gear shimmers in blue."),
        Info("GlintPink.mcpack", "Glint Pink", "Enchanted gear shimmers in pink."),
        Info("GlintRed.mcpack", "Glint Red", "Enchanted gear shimmers in red."),
        // ---- Donut ----
        Info("DonutTheme.mcpack", "Donut Theme", "A bakery look: chocolate dirt, glaze sand, biscuit stone and golden dough planks."),
        Info("DonutPink.mcpack", "Donut Pink", "Strawberry-frosting pink stone, sand and planks. Smooth and soft."),
        Info("DonutDark.mcpack", "Donut Dark", "Dark chocolate stone and deepslate. Easy on the eyes at night."),
        Info("SprinkleLeaves.mcpack", "Sprinkle Leaves", "Solid leaves covered in colourful sprinkles. Opaque, so lighter on the GPU too."),
        Info("ValuablesPop.mcpack", "Valuables Pop", "Diamonds, emeralds, ingots and nuggets in bold colours. Easy to spot in chests and on the ground."),
        Info("SpawnerGlow.mcpack", "Spawner Glow", "Spawner cages in bright cyan so a spawner room stands out from ordinary stone."),
        Info("SweetPlanks.mcpack", "Sweet Planks", "Planks striped like frosting: pink, chocolate and vanilla."),
        // ---- Skyboxes: replace the real Overworld sky (a cubemap), not an overlay ----
        Info("SkyNight.mcpack", "Sky: Night", "Real skybox: deep blue night sky full of stars. Overworld only. Turn off Vibrant Visuals / deferred lighting."),
        Info("SkySunset.mcpack", "Sky: Sunset", "Real skybox: purple overhead with an orange sunset glow at the horizon. Overworld only."),
        Info("SkyAurora.mcpack", "Sky: Aurora", "Real skybox: dark sky with green and violet aurora ribbons. Overworld only."),
        Info("SkyNebula.mcpack", "Sky: Nebula", "Real skybox: purple space with soft pink and blue nebula clouds. Overworld only."),
        Info("SkyVoid.mcpack", "Sky: Void", "Real skybox: almost black with sharp stars. Overworld only."),
    )

    /** Copies the pack out of the APK and opens it in Minecraft. Returns false if the asset is missing. */
    fun install(ctx: Context, info: Info): Boolean {
        return try {
            val out = File(File(ctx.cacheDir, "packs").also { it.mkdirs() }, info.file)
            ctx.assets.open("packs/${info.file}").use { input -> out.outputStream().use { input.copyTo(it) } }
            SkinPack.install(ctx, out)
            true
        } catch (t: Throwable) {
            false
        }
    }
}
