package com.bbbond.dshapp.localization

import android.app.Application
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat

/** Native resource access for callbacks, repositories, and other non-Compose callers.
 * Holds only the application context. Resolve on every call so language changes never
 * leave a cached Resources instance or translated enum label in the old language.
 */
object AppStrings {
    private lateinit var application: Application

    fun initialize(context: Application) {
        application = context
    }

    fun get(@StringRes id: Int, vararg args: Any?): String {
        val context = ContextCompat.getContextForLanguage(application)
        return if (args.isEmpty()) context.getString(id) else context.getString(id, *args)
    }
}
