package dev.myclient.core.auth

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import net.lenni0451.commons.httpclient.RetryHandler
import net.raphimc.minecraftauth.MinecraftAuth
import net.raphimc.minecraftauth.step.bedrock.session.StepFullBedrockSession.FullBedrockSession
import net.raphimc.minecraftauth.step.msa.StepMsaDeviceCode.MsaDeviceCodeCallback
import java.io.File

/** Microsoft device-code sign-in, identical flow to WClient. Call off the main thread. */
object Accounts {

    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val flow get() = MinecraftAuth.BEDROCK_DEVICE_CODE_LOGIN

    /** Loads a cached session if [cacheFile] exists, otherwise starts a device-code login. */
    fun login(cacheFile: File, onCode: (url: String, code: String) -> Unit): FullBedrockSession {
        loadCached(cacheFile)?.let { return it }

        val http = MinecraftAuth.createHttpClient().apply {
            connectTimeout = 30000
            readTimeout = 30000
            setRetryHandler(RetryHandler(3, Int.MAX_VALUE))
        }
        val session = flow.getFromInput(http, MsaDeviceCodeCallback { onCode(it.directVerificationUri, it.userCode) })
        save(cacheFile, session)
        return session
    }

    /** Why the last [loadCached] found a file but could not read it (null = no problem). */
    @Volatile var lastLoadError: String? = null

    /** Reads the saved sign-in; if the file is damaged (a write cut short) the copy made before the last save is tried. */
    fun loadCached(cacheFile: File): FullBedrockSession? {
        lastLoadError = null
        for (f in listOf(cacheFile, File(cacheFile.path + ".bak"))) {
            if (!f.exists()) continue
            try {
                return flow.fromJson(JsonParser.parseString(f.readText()).asJsonObject)
            } catch (t: Throwable) {
                lastLoadError = t.message ?: t.javaClass.simpleName
            }
        }
        return null
    }

    fun refresh(session: FullBedrockSession, cacheFile: File? = null): FullBedrockSession {
        val http = MinecraftAuth.createHttpClient().apply {
            connectTimeout = 10000
            readTimeout = 15000
            setRetryHandler(RetryHandler(2, Int.MAX_VALUE))
        }
        return flow.refresh(http, session).also { if (cacheFile != null) save(cacheFile, it) }
    }

    fun save(cacheFile: File, session: FullBedrockSession) {
        cacheFile.parentFile?.mkdirs()
        val text = gson.toJson(flow.toJson(session))
        // write to a temporary file first, then swap it in, so a crash or a closed app can never leave half a file
        val tmp = File(cacheFile.path + ".tmp")
        tmp.writeText(text)
        if (cacheFile.exists()) runCatching { cacheFile.copyTo(File(cacheFile.path + ".bak"), overwrite = true) }
        if (!tmp.renameTo(cacheFile)) { cacheFile.writeText(text); tmp.delete() }
    }

    fun signOut(cacheFile: File) {
        cacheFile.delete()
        File(cacheFile.path + ".bak").delete()
        File(cacheFile.path + ".tmp").delete()
    }
}
