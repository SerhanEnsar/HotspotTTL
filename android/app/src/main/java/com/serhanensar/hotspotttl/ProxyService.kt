package com.serhanensar.hotspotttl

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * [ProxyServer]'ı ekran kapalıyken de çalışır tutan ön plan servisi. Hotspot'u paylaşan
 * telefonda kullanılır; hotspot'a bağlanan cihazda [TtlVpnService] kullanılır.
 */
class ProxyService : Service() {

    private var server: ProxyServer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            showNotification()
            if (server == null) startServer()
        } catch (e: Exception) {
            Log.e(TAG, "Proxy başlatılamadı", e)
            lastError = if (e is IOException) "$PORT portu kullanımda" else "Proxy başlatılamadı"
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    @SuppressLint("WakelockTimeout") // kullanıcı kapatana kadar çalışmalı; hotspot zaten açık
    private fun startServer() {
        val s = ProxyServer(PORT, acceptClient = { _, local -> isHotspotAddress(local) })
        s.start()
        server = s
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HotspotTTL:proxy")
            .apply { acquire() }
        lastError = null
        running = s
    }

    override fun onDestroy() {
        running = null
        server?.stop()
        server = null
        wakeLock?.release()
        wakeLock = null
        super.onDestroy()
    }

    @Volatile private var knownAddresses = emptyList<InetAddress>()

    /**
     * Proxy bütün arayüzleri dinler, çünkü hotspot'un adresi her açılışta değişebilir. Hücresel
     * ağdan ya da bağlı olunan Wi-Fi'dan gelen istemciler burada elenir.
     */
    private fun isHotspotAddress(local: InetAddress): Boolean {
        if (local.isLoopbackAddress) return true // telefonun kendisi ve adb forward ile deneme
        if (local in knownAddresses) return true
        knownAddresses = hotspotAddresses(this)
        return local in knownAddresses
    }

    private fun showNotification() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Paylaşım modu", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ProxyService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_antenna)
            .setContentTitle("Hotspot TTL: paylaşım açık")
            .setContentText("Bağlanan cihazlar bu telefonun proxy'sini kullanabilir")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Kapat", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val TAG = "HotspotTTL"
        private const val CHANNEL = "proxy"
        private const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "com.serhanensar.hotspotttl.PROXY_STOP"
        const val PORT = 8080

        /** Çalışan sunucu; kapalıyken null. */
        @Volatile var running: ProxyServer? = null
            private set
        @Volatile var lastError: String? = null
            private set

        fun start(context: Context) {
            // VPN modu bu telefonun kendi trafiğini de 65 yapar; paylaşan telefonda operatör 65 görürdü
            if (TtlVpnService.isRunning) TtlVpnService.stop(context)
            lastError = null
            context.startForegroundService(Intent(context, ProxyService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ProxyService::class.java))
        }

        /**
         * Bu telefonun hotspot'taki (Wi-Fi, USB ya da Bluetooth paylaşımı) IPv4 adresleri. Android
         * bunun için açık bir API sunmuyor: özel adresli arayüzlerden, telefonun kendisinin
         * internete çıktığı ağlara ait olanlar çıkarılınca paylaşım arayüzleri kalıyor.
         */
        fun hotspotAddresses(context: Context): List<InetAddress> {
            val cm = context.getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
            @Suppress("DEPRECATION")
            val upstream = cm.allNetworks.mapNotNull { n ->
                val caps = cm.getNetworkCapabilities(n) ?: return@mapNotNull null
                val isUpstream = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                if (isUpstream) cm.getLinkProperties(n)?.interfaceName else null
            }.toSet()
            return try {
                NetworkInterface.getNetworkInterfaces().toList()
                    .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && it.name !in upstream }
                    .flatMap { it.inetAddresses.toList() }
                    .filter { it is Inet4Address && it.isSiteLocalAddress }
            } catch (_: IOException) {
                emptyList()
            }
        }
    }
}
