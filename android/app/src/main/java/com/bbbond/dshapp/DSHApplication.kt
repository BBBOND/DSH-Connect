package com.bbbond.dshapp

import android.app.Application
import com.bbbond.dshapp.localization.AppStrings

class DSHApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppStrings.initialize(this)
    }
}
