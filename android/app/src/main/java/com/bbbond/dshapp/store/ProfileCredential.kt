package com.bbbond.dshapp.store

import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings

import com.bbbond.dshapp.crypto.VaultCipher
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.token.TokenUrl
import com.bbbond.dshapp.token.UrlNormalizer
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 凭据及其使用范围一同接受 GCM 认证。普通 class 不会把成员拼进 toString。 */
@Serializable
private class ProfileCredential(
    val profileId: String,
    val baseUrl: String,
    val paramName: String,
    val token: String,
)

internal fun VaultCipher.sealCredential(profile: ConnectionProfile, token: String): String {
    try {
        val baseUrl = requireNotNull(UrlNormalizer.normalize(profile.baseUrl)).baseUrl
        val param = profile.credentialParamName ?: TokenUrl.CREDENTIAL_PARAM
        require(param == TokenUrl.CREDENTIAL_PARAM)
        val credential = ProfileCredential(profile.id, baseUrl, param, token)
        val bytes = Json.encodeToString(credential).encodeToByteArray()
        return try {
            Base64.getEncoder().encodeToString(encrypt(bytes))
        } finally {
            bytes.fill(0)
        }
    } catch (_: Exception) {
        // 序列化/解析异常可能附带输入片段，不能向上传递。
        throw VaultException.WriteFailed(IllegalStateException(AppStrings.get(R.string.profile_credential_could_not_encrypt_credentials)))
    }
}

internal fun VaultCipher.openCredentialToken(profile: StoredProfile): String? {
    val encrypted = profile.encryptedCredential ?: return null
    try {
        val bytes = decrypt(Base64.getDecoder().decode(encrypted))
        val credential = try {
            Json.decodeFromString<ProfileCredential>(bytes.decodeToString())
        } finally {
            bytes.fill(0)
        }
        require(credential.profileId == profile.id && credential.baseUrl == profile.baseUrl)
        require(UrlNormalizer.normalize(profile.baseUrl)?.baseUrl == profile.baseUrl)
        require(credential.paramName == TokenUrl.CREDENTIAL_PARAM && credential.token.isNotBlank())
        return credential.token
    } catch (_: Exception) {
        throw VaultException.DecryptFailed(null)
    }
}
