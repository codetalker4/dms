package com.distribution.mobile

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import com.distribution.mobile.core.Diagnostics
import coil.ImageLoader
import coil.ImageLoaderFactory
import okhttp3.OkHttpClient
import javax.inject.Inject

@HiltAndroidApp class DistributionApp : Application(), ImageLoaderFactory {
    @Inject lateinit var imageClient: OkHttpClient

    override fun newImageLoader() = ImageLoader.Builder(this).okHttpClient { imageClient }.build()
    override fun onCreate() {
        super.onCreate()
        Diagnostics.initialize(this)
    }
}
