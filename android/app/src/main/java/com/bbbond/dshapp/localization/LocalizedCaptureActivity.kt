package com.bbbond.dshapp.localization

import android.content.Context
import androidx.core.content.ContextCompat
import com.journeyapps.barcodescanner.CaptureActivity

/** The scanner uses a plain Activity; apply AndroidX app locales on Android 12 and earlier. */
class LocalizedCaptureActivity : CaptureActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(ContextCompat.getContextForLanguage(newBase))
    }
}
