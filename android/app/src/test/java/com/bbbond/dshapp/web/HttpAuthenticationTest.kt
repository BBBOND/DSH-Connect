package com.bbbond.dshapp.web

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpAuthenticationTest {
    @Test fun noChallengePreservesNormalSessionRecovery() {
        assertFalse(HttpAuthentication.hasUnsupportedChallenge(emptyList()))
        assertFalse(HttpAuthentication.hasUnsupportedChallenge(listOf("", "  ")))
    }

    @Test fun bearerChallengeAndParametersPreserveTokenRecovery() {
        assertFalse(HttpAuthentication.hasUnsupportedChallenge(listOf("bEaReR realm=\"DSH\", error=\"invalid_token\"")))
    }

    @Test fun passwordAndUnknownSchemesBlockTokenReplay() {
        listOf("Basic realm=\"DSH\"", "dIgEsT realm=\"DSH\", nonce=\"n\"", "NTLM", "Negotiate token", "CustomAuth value").forEach {
            assertTrue(it, HttpAuthentication.hasUnsupportedChallenge(listOf(it)))
        }
    }

    @Test fun multipleChallengesCannotHideAPasswordSchemeBehindBearer() {
        assertTrue(HttpAuthentication.hasUnsupportedChallenge(listOf("Bearer realm=\"DSH\", Basic realm=\"proxy\"")))
        assertTrue(HttpAuthentication.hasUnsupportedChallenge(listOf("Bearer realm=\"DSH\"", "Digest realm=\"proxy\"")))
    }

    @Test fun quotedCommasEscapedQuotesAndParameterNamesAreNotSchemes() {
        assertFalse(HttpAuthentication.hasUnsupportedChallenge(listOf("Bearer realm=\"DSH, Basic \\\"quoted\\\"\", Basic =\"parameter\"")))
        assertTrue(HttpAuthentication.hasUnsupportedChallenge(listOf("Bearer realm=\"DSH, Basic\", Digest realm=\"proxy\"")))
    }
}
