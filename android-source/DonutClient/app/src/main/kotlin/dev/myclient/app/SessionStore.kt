package dev.myclient.app

import android.content.Context
import dev.myclient.core.auth.Accounts
import net.raphimc.minecraftauth.step.bedrock.session.StepFullBedrockSession.FullBedrockSession
import java.io.File

/** Keeps the Minecraft/Microsoft session encrypted with this installation's Android Keystore key. */
object SessionStore {
    private fun temp(ctx: Context) = File(ctx.cacheDir, "session-working.json")

    @Synchronized
    fun load(ctx: Context, encryptedFile: File): FullBedrockSession? {
        val plain = DeviceVault.read(encryptedFile) ?: return null
        val temp = temp(ctx)
        return try {
            temp.writeText(plain)
            Accounts.loadCached(temp)
        } finally {
            temp.delete()
        }
    }

    @Synchronized
    fun login(
        ctx: Context,
        encryptedFile: File,
        onCode: (url: String, code: String) -> Unit
    ): FullBedrockSession {
        val temp = temp(ctx)
        try {
            DeviceVault.read(encryptedFile)?.let { temp.writeText(it) }
            val session = Accounts.login(temp, onCode)
            DeviceVault.write(encryptedFile, temp.readText())
            return session
        } finally {
            temp.delete()
            File(temp.path + ".bak").delete()
            File(temp.path + ".tmp").delete()
        }
    }

    @Synchronized
    fun save(ctx: Context, encryptedFile: File, session: FullBedrockSession) {
        val temp = temp(ctx)
        try {
            Accounts.save(temp, session)
            DeviceVault.write(encryptedFile, temp.readText())
        } finally {
            temp.delete()
            File(temp.path + ".bak").delete()
            File(temp.path + ".tmp").delete()
        }
    }

    @Synchronized
    fun signOut(ctx: Context, encryptedFile: File) {
        DeviceVault.delete(encryptedFile)
        val temp = temp(ctx)
        temp.delete()
        File(temp.path + ".bak").delete()
        File(temp.path + ".tmp").delete()
    }
}
