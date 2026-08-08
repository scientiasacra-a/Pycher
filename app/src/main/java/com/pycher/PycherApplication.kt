package com.pycher

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.pycher.data.network.AppDns
import com.pycher.di.AppContainer
import okhttp3.OkHttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

class PycherApplication : Application(), ImageLoaderFactory {

    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient(
            OkHttpClient.Builder()
                .dns(AppDns)
                .build(),
        )
        .build()

    override fun onCreate() {
        super.onCreate()
        CrashLogger.install(this)
        container = AppContainer(this)
        container.settings.settings
            .onEach { AppDns.select(it.dnsProvider) }
            .launchIn(appScope)

        container.mintTaskRunner.activeWork
            .onEach { active ->
                if (active) runCatching {
                    ContextCompat.startForegroundService(this, Intent(this, TaskRunnerService::class.java))
                }
            }
            .launchIn(appScope)
    }
}
