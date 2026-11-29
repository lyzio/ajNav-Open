package io.github.lyzio.ajnav

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import io.github.lyzio.ajnav.feature.charging.nobil.NobilCacheRepository
import javax.inject.Inject

@HiltAndroidApp
class AjNavApp : Application() {

    @Inject lateinit var nobil: NobilCacheRepository

    override fun onCreate() {
        super.onCreate()
        // NOBIL station data (design §4.4 C): at most one small check a day, in the background.
        nobil.refreshInBackground()
    }
}
