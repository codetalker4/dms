package com.distribution.mobile

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import com.distribution.mobile.core.Diagnostics

@HiltAndroidApp class DistributionApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Diagnostics.initialize(this)
    }
}
