package org.opendroid.dive

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.util.Log

class CaptureService : Service() {
    private var manager: ScreenCaptureManager? = null
    private var owner: DiveSession? = null

    override fun onBind(intent: Intent?) = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            owner?.stop("Stopped from notification")
            shutdown()
            return START_NOT_STICKY
        }
        val session = DiveAccessibilityService.active?.session
        if (session == null || intent == null || intent.getStringExtra("id") != session.id ||
            !session.wantsCapture || manager != null) {
            shutdown()
            return START_NOT_STICKY
        }
        owner = session
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("review", "Screen review",
                NotificationManager.IMPORTANCE_LOW))
            val stop = PendingIntent.getService(this, 0, Intent(this, CaptureService::class.java)
                .setAction("STOP"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification = Notification.Builder(this, "review")
                .setSmallIcon(R.drawable.ic_dive).setContentTitle("Dive · screen review on")
                .setContentText("Tap to end the session").setContentIntent(stop)
                .setOngoing(true).addAction(Notification.Action.Builder(null, "Stop", stop).build())
                .build()
            startForeground(40, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val consent = checkNotNull(intent.getParcelableExtra<Intent>("consent"))
            val projection = checkNotNull(getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(Activity.RESULT_OK, consent))
            val engine = try {
                ScreenCaptureManager(overlayContext(), projection, { session.stop("Screen sharing ended or resized") })
            } catch (e: Exception) {
                cleanup("unattached projection") { projection.stop() }
                throw e
            }
            manager = engine
            engine.open()
            session.attach(engine, ::shutdown)
        } catch (e: Exception) {
            Log.e("Dive", "Capture startup failed (" + e.javaClass.simpleName + ")")
            session.stop("Could not start capture")
            shutdown()
        }
        return START_NOT_STICKY
    }
    private fun shutdown() {
        owner = null
        manager?.close()
        manager = null
        cleanup("foreground notification") { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }
    override fun onDestroy() {
        val previous = owner
        owner = null
        manager?.close()
        manager = null
        previous?.stop("Capture service closed")
        super.onDestroy()
    }
}
