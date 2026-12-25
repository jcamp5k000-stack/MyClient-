package dev.myclient.core.auth

import net.raphimc.minecraftauth.step.bedrock.session.StepFullBedrockSession.FullBedrockSession
import org.jose4j.json.internal.json_simple.JSONObject
import org.jose4j.jws.JsonWebSignature
import org.jose4j.jwt.JwtClaims
import org.jose4j.jwt.consumer.JwtConsumerBuilder
import org.jose4j.jwx.HeaderParameterNames
import java.security.KeyFactory
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale
import java.util.UUID

/** Builds the login chain and skin JWT the server expects (same approach as WClient). */
object AuthUtils {

    private const val MOJANG_PUBLIC_KEY =
        "MHYwEAYHKoZIzj0CAQYFK4EEACIDYgAECRXueJeTDqNRRgJi/vlRufByu/2G0i2Ebt6YMar5QX/R0DIIyrJMcUpruK4QveTfJSTp3Shlq4Gk34cD/4GUWwkv0DVuzeuB+tXija7HBxii03NHDbPAD0AKnLr2wdAp"

    private val mojangPublicKey: ECPublicKey by lazy {
        KeyFactory.getInstance("EC")
            .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(MOJANG_PUBLIC_KEY))) as ECPublicKey
    }

    fun fetchOnlineChain(session: FullBedrockSession): List<String> {
        val publicKeyB64 = Base64.getEncoder().encodeToString(session.mcChain.publicKey.encoded)
        val consumer = JwtConsumerBuilder()
            .setAllowedClockSkewInSeconds(60)
            .setVerificationKey(mojangPublicKey)
            .build()
        val mojangJws = consumer.process(session.mcChain.mojangJwt).joseObjects[0] as JsonWebSignature

        val claims = JwtClaims().apply {
            setClaim("certificateAuthority", true)
            setClaim("identityPublicKey", mojangJws.getHeader("x5u"))
            setExpirationTimeMinutesInTheFuture((2 * 24 * 60).toFloat())
            setNotBeforeMinutesInThePast(1f)
        }
        val selfSigned = JsonWebSignature().apply {
            payload = claims.toJson()
            key = session.mcChain.privateKey
            algorithmHeaderValue = "ES384"
            setHeader(HeaderParameterNames.X509_URL, publicKeyB64)
        }
        return listOf(selfSigned.compactSerialization, session.mcChain.mojangJwt, session.mcChain.identityJwt)
    }

    fun fetchOnlineSkinData(session: FullBedrockSession, skinData: JSONObject, host: String, port: Int, deviceId: String): String {
        val publicKeyB64 = Base64.getEncoder().encodeToString(session.mcChain.publicKey.encoded)
        skinData["PlayFabId"] = session.playFabToken.playFabId.lowercase(Locale.ROOT)
        skinData["DeviceId"] = deviceId
        skinData["DeviceOS"] = 1
        skinData["ThirdPartyName"] = session.mcChain.displayName
        skinData["ServerAddress"] = "$host:$port"

        val jws = JsonWebSignature().apply {
            algorithmHeaderValue = "ES384"
            setHeader(HeaderParameterNames.X509_URL, publicKeyB64)
            payload = skinData.toJSONString()
            key = session.mcChain.privateKey
        }
        return jws.compactSerialization
    }
}
