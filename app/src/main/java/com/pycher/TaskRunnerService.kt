package com.pycher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * A foreground service that keeps the process alive while [com.pycher.data.wallet.MintTaskRunner] has in-flight work
 * — chiefly the post-mint NFT auto-forward, which waits for the mint receipt then transfers each token and would
 * otherwise be killed if Android reclaims a backgrounded app. It is STARTED from the (foreground) Mint flow the moment
 * work begins (see [PycherApplication]) and STOPS itself the moment the runner goes idle. It runs no wallet logic of
 * its own — the work stays on the app scope; this only holds the OS "don't kill me" state around it.
 */
class TaskRunnerService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var watch: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must call startForeground promptly after startForegroundService, or the OS kills us.
        ServiceCompat.startForeground(
            this,
            NOTIF_ID,
            buildNotification(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        if (watch == null) {
            val runner = (application as PycherApplication).container.mintTaskRunner
            watch = scope.launch {
                runner.activeWork.collect { active ->
                    if (!active) {
                        ServiceCompat.stopForeground(this@TaskRunnerService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
        return START_NOT_STICKY // if the process dies anyway, don't resurrect a service with no work to do
    }

    override fun onDestroy() {
        watch?.cancel(); watch = null
        scope.cancel()
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Background tasks", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shown while Pycher is finishing a mint or moving minted NFTs."
                },
            )
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Pycher")
            .setContentText("Finishing your transaction…")
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "pycher_tasks"
        private const val NOTIF_ID = 1001
    }
}
