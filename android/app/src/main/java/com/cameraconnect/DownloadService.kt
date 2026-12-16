package com.cameraconnect

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Keeps the process alive (screen off / app in background) while a long batch downloads. */
class DownloadService : Service() {
    override fun attachBaseContext(b: android.content.Context) = super.attachBaseContext(LocaleHelper.wrap(b))
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW))
        val max = i?.getIntExtra("max", 0) ?: 0
        val cur = i?.getIntExtra("cur", 0) ?: 0
        val n = Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Camera Connect")
            .setContentText(i?.getStringExtra("text") ?: t(R.string.notif_downloading))
            .setProgress(max, cur, max == 0)
            .setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(1, n)
        return START_NOT_STICKY
    }

    companion object { const val CH = "download" }
}
