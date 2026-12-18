package com.bbbond.dshapp

import android.app.Application
import com.bbbond.dshapp.localization.AppStrings
import com.bbbond.dshapp.update.AppUpdateManager

class DSHApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppStrings.initialize(this)
        // 进程重启后按实际安装版本与待安装记录对账（更新成功/中断清理）。
        AppUpdateManager.initialize(this)
        AppUpdateManager.onForeground(this)
    }
}
