package dev.myclient.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Builds a normal Minecraft resource pack (.mcpack) that re-skins items on YOUR game only.
 * Nothing touches the server: it is the same as installing a texture pack from the Minecraft menu.
 * Pick an image, choose which item it replaces, build, and import the pack into Minecraft.
 */
object SkinPack {

    /** Tools that come in several materials: label -> file suffix. */
    val materialTools = linkedMapOf("Sword" to "sword", "Axe" to "axe", "Pickaxe" to "pickaxe", "Shovel" to "shovel", "Hoe" to "hoe")
    val materials = listOf("wooden", "stone", "iron", "golden", "diamond", "netherite")

    /** Single items: label -> texture file name (without .png). Some may not exist in every game version. */
    val singles = linkedMapOf(
        "Bow" to "bow_standby", "Trident" to "trident", "Mace" to "mace", "Shears" to "shears",
        "Fishing rod" to "fishing_rod_uncast", "Totem" to "totem", "Golden apple" to "apple_golden",
        "Ender pearl" to "ender_pearl", "Arrow" to "arrow"
    )

    private const val SIZE = 64

    private fun dir(ctx: Context) = File(ctx.filesDir, "skins").also { it.mkdirs() }

    /** Names of textures you already set, e.g. "diamond_sword". */
    fun saved(ctx: Context): List<String> =
        dir(ctx).listFiles { f -> f.extension == "png" }?.map { it.nameWithoutExtension }?.sorted() ?: emptyList()

    fun remove(ctx: Context, texture: String) { File(dir(ctx), "$texture.png").delete() }

    /** Reads the picked image, squares it, scales it to 64x64 and keeps it for [textures]. */
    fun save(ctx: Context, uri: Uri, textures: List<String>): Boolean {
        val src = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return false
        val side = minOf(src.width, src.height)
        val square = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
        val scaled = Bitmap.createScaledBitmap(square, SIZE, SIZE, false)
        val bytes = ByteArrayOutputStream().also { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        for (t in textures) File(dir(ctx), "$t.png").writeBytes(bytes)
        return true
    }

    /** Zips everything into cache/skin-pack/donutclient-skins.mcpack. Returns null when there are no skins. */
    fun build(ctx: Context): File? {
        val files = dir(ctx).listFiles { f -> f.extension == "png" }?.toList().orEmpty()
        if (files.isEmpty()) return null
        val prefs = ctx.getSharedPreferences("skinpack", Context.MODE_PRIVATE)
        val headerId = prefs.getString("hid", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("hid", it).apply() }
        val moduleId = prefs.getString("mid", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("mid", it).apply() }
        // Minecraft only re-imports a pack with the same id when its version number is higher.
        val patch = prefs.getInt("patch", 0) + 1
        prefs.edit().putInt("patch", patch).apply()

        val manifest = """
            {
              "format_version": 2,
              "header": {
                "name": "Donut Client skins",
                "description": "Custom item skins made with Donut Client",
                "uuid": "$headerId",
                "version": [1, 0, $patch],
                "min_engine_version": [1, 20, 0]
              },
              "modules": [
                { "type": "resources", "uuid": "$moduleId", "version": [1, 0, $patch] }
              ]
            }
        """.trimIndent()

        val out = File(ctx.cacheDir, "skin-pack").also { it.mkdirs() }.let { File(it, "donutclient-skins.mcpack") }
        ZipOutputStream(out.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json")); zip.write(manifest.toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("pack_icon.png")); zip.write(files.first().readBytes()); zip.closeEntry()
            for (f in files) {
                // Bedrock calls these wood_* and gold_* ; write both spellings so it works either way.
                val names = linkedSetOf(f.name, f.name.replace("wooden_", "wood_").replace("golden_", "gold_"))
                for (n in names) {
                    zip.putNextEntry(ZipEntry("textures/items/$n")); zip.write(f.readBytes()); zip.closeEntry()
                }
            }
        }
        return out
    }

    /** Opens the pack in Minecraft (it imports it); falls back to a share sheet. */
    fun install(ctx: Context, file: File) {
        val uri = FileProvider.getUriForFile(ctx, "dev.myclient.app.files", file)
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/octet-stream")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ctx.startActivity(Intent(view).setPackage("com.mojang.minecraftpe"))
        } catch (t: Throwable) {
            runCatching { ctx.startActivity(Intent.createChooser(view, "Open donutclient-skins.mcpack with Minecraft").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
}
