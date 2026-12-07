package com.bbbond.dshapp.store

import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.token.CleartextPolicy
import com.bbbond.dshapp.token.UrlNormalizer

/** Public scan outcomes contain only publishable metadata, never launch credentials. */
sealed interface ScannedConnectionResult {
    data class Saved(val profile: ConnectionProfile, val created: Boolean) : ScannedConnectionResult {
        val requiresPrivateHttpConsent: Boolean
            get() = UrlNormalizer.cleartextPolicy(profile.baseUrl, profile.allowPrivateHttp) == CleartextPolicy.blockedNotConfirmed
    }
    data object InvalidCode : ScannedConnectionResult
    data object PublicHttp : ScannedConnectionResult
    data object SaveFailed : ScannedConnectionResult
}
