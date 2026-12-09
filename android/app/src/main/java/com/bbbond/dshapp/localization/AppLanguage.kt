package com.bbbond.dshapp.localization

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.bbbond.dshapp.R

enum class AppLanguage(val tag: String, val labelRes: Int) {
    SYSTEM("", R.string.language_system),
    CHINESE("zh-Hans", R.string.language_chinese),
    ENGLISH("en", R.string.language_english);

    fun apply() {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
    }

    companion object {
        fun current(): AppLanguage {
            val language = AppCompatDelegate.getApplicationLocales()[0]?.language
            return entries.firstOrNull { it.tag.startsWith(language ?: "--") } ?: SYSTEM
        }
    }
}
