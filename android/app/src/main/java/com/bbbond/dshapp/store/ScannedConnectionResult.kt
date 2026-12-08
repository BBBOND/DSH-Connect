package com.bbbond.dshapp.store

import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.web.CleartextGate

/** Public scan outcomes contain only publishable metadata, never launch credentials. */
sealed interface ScannedConnectionResult {
    data class Saved(val profile: ConnectionProfile, val created: Boolean) : ScannedConnectionResult {
        val requiresHttpConsent: Boolean
            get() = !CleartextGate.allowed(profile.baseUrl, profile.allowPrivateHttp)
    }
    data object InvalidCode : ScannedConnectionResult
    data object SaveFailed : ScannedConnectionResult
}
