package com.bbbond.dshapp.token

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 纯函数策略：换 Origin 不静默沿用/丢弃旧令牌；同源留空保留；显式清除删除；新值替换。 */
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN")
class CredentialEditPolicyTest {
    private val old = "https://old.example.com/ui/"
    private val token = "saved-secret"

    private fun resolve(
        original: String? = old,
        hasSaved: Boolean = true,
        destination: String = old,
        text: String = "",
        edited: Boolean = false,
        cleared: Boolean = false,
    ) = CredentialEditPolicy.resolve(original, hasSaved, destination, text, edited, cleared)

    @Test fun sameOriginBlankKeepsSavedToken() {
        assertEquals(
            CredentialEditResult.Decided(CredentialDecision.KeepSaved),
            resolve(),
        )
    }

    @Test fun sameOriginPathChangeStillKeepsSavedToken() {
        assertEquals(
            CredentialEditResult.Decided(CredentialDecision.KeepSaved),
            resolve(destination = "https://old.example.com/other/"),
        )
    }

    @Test fun sameOriginHostCaseDoesNotRequireReplacement() {
        assertEquals(
            CredentialEditResult.Decided(CredentialDecision.KeepSaved),
            resolve(destination = "https://OLD.example.com/ui/"),
        )
    }

    @Test fun changedHostWithSavedTokenIsBlocked() {
        assertEquals(
            CredentialEditResult.ReplacementRequiredForNewOrigin,
            resolve(destination = "https://new.example.com/ui/"),
        )
    }

    @Test fun changedPortWithSavedTokenIsBlocked() {
        assertEquals(
            CredentialEditResult.ReplacementRequiredForNewOrigin,
            resolve(destination = "https://old.example.com:8443/ui/"),
        )
    }

    @Test fun changedSchemeWithSavedTokenIsBlocked() {
        assertEquals(
            CredentialEditResult.ReplacementRequiredForNewOrigin,
            resolve(destination = "http://old.example.com/ui/"),
        )
    }

    @Test fun newTokenMayBeUsedOnNewOrigin() {
        assertEquals(
            CredentialEditResult.Decided(CredentialDecision.Replace("new-secret")),
            resolve(destination = "https://new.example.com/ui/", text = "  new-secret  ", edited = true),
        )
    }

    @Test fun blankEditedFieldIsNotAnImplicitClearAcrossOrigins() {
        assertEquals(
            CredentialEditResult.ReplacementRequiredForNewOrigin,
            resolve(destination = "https://new.example.com/ui/", edited = true),
        )
    }

    @Test fun blankEditedFieldKeepsSavedTokenOnSameOrigin() {
        assertEquals(
            CredentialEditResult.Decided(CredentialDecision.KeepSaved),
            resolve(edited = true),
        )
    }

    @Test fun explicitClearWorksOnNewOrigin() {
        assertEquals(
            CredentialEditResult.Decided(CredentialDecision.ClearSaved),
            resolve(destination = "https://new.example.com/ui/", edited = true, cleared = true),
        )
    }

    @Test fun typingAgainCancelsPreviousClearIntent() {
        assertEquals(
            CredentialEditResult.Decided(CredentialDecision.Replace("typed-later")),
            resolve(text = "typed-later", edited = true, cleared = true),
        )
    }

    @Test fun blankWithoutSavedTokenIsNoOp() {
        assertEquals(
            CredentialEditResult.Decided(CredentialDecision.None),
            resolve(hasSaved = false),
        )
        assertEquals(
            CredentialEditResult.Decided(CredentialDecision.None),
            resolve(original = null, hasSaved = false, destination = "https://new.example.com/ui/"),
        )
    }

    @Test fun messageNamesBothChoices() {
        assertTrue(CredentialEditPolicy.ORIGIN_CHANGED_MESSAGE.contains("清除旧令牌"))
        assertTrue(CredentialEditPolicy.ORIGIN_CHANGED_MESSAGE.contains("输入新令牌"))
    }

    // 草稿脏判定：只比较用户可编辑内容与显式清除意图。

    private fun baseline() = BindDraft(url = old, token = token, name = "NAS", setDefault = true)

    @Test fun draftComparesOnlyEditableContent() {
        val baseline = baseline()
        assertTrue(baseline.hasSameContent(baseline.copy()))
        assertFalse(baseline.hasSameContent(baseline.copy(name = "Other")))
        assertFalse(baseline.hasSameContent(baseline.copy(url = "https://new.example.com/ui/")))
        assertFalse(baseline.hasSameContent(baseline.copy(token = "")))
        assertFalse(baseline.hasSameContent(baseline.copy(setDefault = false)))
    }

    @Test fun draftKeepsExplicitClearIntent() {
        val baseline = baseline()
        val cleared = baseline.copy(token = "", tokenCleared = true)
        assertFalse(cleared.hasSameContent(baseline))
        assertTrue(cleared.copy(favorite = false).hasSameContent(cleared))
        assertFalse(cleared.copy(favorite = true).hasSameContent(cleared))
        assertFalse(cleared.copy(allowPrivateHttp = true).hasSameContent(cleared))
    }
}
