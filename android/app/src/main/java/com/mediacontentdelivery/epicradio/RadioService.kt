package com.mediacontentdelivery.epicradio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import org.json.JSONObject
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

/**
 * The radio in the pocket: keeps the line to the show box open with the screen off,
 * buzzes the same patterns as the Crew Radio page, and turns the phone's PTT key into
 * press = COPY, hold 1 second = HUSH (Director) or REQUEST HUSH (everyone else).
 */
class RadioService : Service() {

    companion object {
        const val ACTION_LEAVE = "com.mediacontentdelivery.epicradio.LEAVE"
        private const val LINK = "link"
        private const val MSGS = "radio"
        private const val NOTE_ID = 1
        @Volatile var instance: RadioService? = null

        /** Same channels as radio.js */
        private val CHANNEL = mapOf(
            "A1 Audio" to "Audio", "Stream" to "Audio", "Camera" to "Stage", "Lighting" to "Stage",
            "Stage manager" to "Stage", "Floor" to "Stage", "Runner" to "Stage",
            "Usher" to "Front of house", "Security" to "Security"
        )

        /** Vendor PTT keys sent as broadcasts (RugGear, Sonim). XCover/HMD: map the key to open Crew Radio. */
        private val PTT_ACTIONS = listOf(
            "android.intent.action.PTT.down", "android.intent.action.PTT.up",
            "com.sonim.intent.action.PTT_KEY_DOWN", "com.sonim.intent.action.PTT_KEY_UP"
        )

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, RadioService::class.java))
        }
    }

    @Volatile private var running = false
    @Volatile private var myName = ""
    @Volatile private var myRole = ""
    @Volatile private var lastRef: String? = null
    @Volatile private var linked = false
    private var worker: Thread? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private val main = Handler(Looper.getMainLooper())
    private var alertId = 100

    /* ---------------- PTT: press = COPY, hold = HUSH ---------------- */
    private var downAt = 0L
    private var holdFired = false
    private val holdRun = Runnable { holdFired = true; hush() }

    fun pttDown() {
        if (downAt != 0L) return
        downAt = System.currentTimeMillis()
        holdFired = false
        main.postDelayed(holdRun, 1000)
    }

    fun pttUp() {
        main.removeCallbacks(holdRun)
        if (downAt != 0L && !holdFired) copy()
        downAt = 0L
    }

    private val ptt = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val a = intent.action ?: return
            if (a.endsWith("down", ignoreCase = true)) pttDown() else pttUp()
        }
    }

    /* ---------------- lifecycle ---------------- */
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        channels()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTE_ID, note("Connecting to the show box…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        } else {
            startForeground(NOTE_ID, note("Connecting to the show box…"))
        }
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "epicradio:link").apply {
            setReferenceCounted(false); acquire()
        }
        val wm = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifi = wm.createWifiLock(mode, "epicradio:link").apply { setReferenceCounted(false); acquire() }
        val f = IntentFilter()
        PTT_ACTIONS.forEach { f.addAction(it) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(ptt, f, Context.RECEIVER_EXPORTED) else registerReceiver(ptt, f)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_LEAVE) {
            BoxTrust.clear(this)
            stopSelf()
            return START_NOT_STICKY
        }
        if (worker == null) {
            running = true
            worker = Thread({ loop() }, "box-link").also { it.start() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        worker?.interrupt()
        worker = null
        try { unregisterReceiver(ptt) } catch (e: Exception) { }
        wake?.release()
        wifi?.release()
        instance = null
        super.onDestroy()
    }

    /* ---------------- the line to the box (Server-Sent Events) ---------------- */
    private fun loop() {
        var wait = 1000L
        while (running) {
            val show = BoxTrust.load(this) ?: break
            try {
                val url = URL(show.base + "/box/events?t=" + URLEncoder.encode(show.token, "UTF-8"))
                val c = url.openConnection() as HttpsURLConnection
                c.sslSocketFactory = BoxTrust.socketFactory(show.caPem)
                c.connectTimeout = 5000
                c.readTimeout = 45000                       // the box beats every 15 s
                c.setRequestProperty("Accept", "text/event-stream")
                val code = c.responseCode
                if (code == 401 || code == 403) {
                    update("Not on this show · scan a new code")
                    c.disconnect()
                    sleep(15000)
                    continue
                }
                if (code != 200) throw IllegalStateException("box answered $code")
                wait = 1000L
                var event = "message"
                val data = StringBuilder()
                c.inputStream.bufferedReader().use { r ->
                    while (running) {
                        val line = r.readLine() ?: break
                        when {
                            line.isEmpty() -> {
                                if (data.isNotEmpty()) handle(event, data.toString())
                                event = "message"; data.setLength(0)
                            }
                            line.startsWith(":") -> Unit
                            line.startsWith("event:") -> event = line.substring(6).trim()
                            line.startsWith("data:") -> {
                                if (data.isNotEmpty()) data.append('\n')
                                data.append(line.substring(5).trimStart())
                            }
                        }
                    }
                }
                c.disconnect()
            } catch (e: Exception) {
                // fall through to retry
            }
            if (linked) { linked = false; update("Link lost · retrying") }
            if (!running) break
            sleep(wait)
            wait = (wait * 2).coerceAtMost(8000L)
        }
    }

    private fun sleep(ms: Long) { try { Thread.sleep(ms) } catch (e: InterruptedException) { } }

    private fun handle(event: String, data: String) {
        val m = try { JSONObject(data) } catch (e: Exception) { return }
        when (event) {
            "hello" -> {
                val me = m.optJSONObject("me")
                myName = me?.optString("name") ?: ""
                myRole = me?.optString("role") ?: ""
                linked = true
                update("$myName · $myRole · on the radio")
            }
            "radio" -> radio(m)
        }
    }

    private fun isDir() = myRole == "Director"
    private fun myChannel() = if (isDir()) "All channels" else (CHANNEL[myRole] ?: "Stage")
    private fun forMe(m: JSONObject): Boolean {
        val ch = m.optString("ch", "All crew")
        return isDir() || ch == "All crew" || ch == myChannel()
    }

    /** Same rules and vibration patterns as radio.js (Android patterns start with a pause). */
    private fun radio(m: JSONObject) {
        if (myName.isNotEmpty() && m.optString("verified") == myName) return
        val from = m.optString("fromRole", "Director")
        when (m.optString("t")) {
            "msg" -> if (forMe(m)) {
                lastRef = m.optString("id")
                buzz(when (m.optString("call")) {
                    "Go" -> longArrayOf(0, 300)
                    "Hold" -> longArrayOf(0, 120, 80, 120, 80, 120)
                    else -> longArrayOf(0, 80, 60, 80)
                })
                alert("${m.optString("ch", "All crew")} · from $from", m.optString("text"))
            }
            "ready" -> if (forMe(m)) {
                buzz(longArrayOf(0, 80, 60, 80, 60, 80))
                alert("Ready check · from $from", m.optString("label"))
            }
            "tasksend" -> if (m.optString("role") == myRole) {
                lastRef = m.optString("id")
                buzz(longArrayOf(0, 80, 60, 80))
                alert("Your cue · from $from", m.optString("text"))
            }
            "phase" -> buzz(longArrayOf(0, 60))
            "mode" -> when (m.optString("mode")) {
                "ready" -> { buzz(longArrayOf(0, 100, 60, 100)); alert("Show", "READY TO GO") }
                "live" -> { buzz(longArrayOf(0, 300)); alert("Show", "● LIVE") }
            }
        }
    }

    /* ---------------- answering ---------------- */
    private fun copy() {
        buzz(longArrayOf(0, 30))
        val page = MainActivity.instance
        if (MainActivity.visible && page != null) { page.pageAction("copy"); return }
        val ref = lastRef ?: return
        send(JSONObject().put("t", "copy").put("ref", ref))
    }

    private fun hush() {
        val kind = if (isDir()) "hush" else "hushreq"
        buzz(longArrayOf(0, 200, 80, 200))
        val page = MainActivity.instance
        if (MainActivity.visible && page != null) { page.pageAction(kind); return }
        send(JSONObject().put("t", kind))
    }

    private fun send(m: JSONObject) {
        val show = BoxTrust.load(this) ?: return
        m.put("id", UUID.randomUUID().toString().replace("-", "").take(16))
        m.put("at", System.currentTimeMillis())
        m.put("who", myName)
        m.put("role", myRole)
        Thread {
            try {
                val c = URL(show.base + "/box/radio").openConnection() as HttpsURLConnection
                c.sslSocketFactory = BoxTrust.socketFactory(show.caPem)
                c.connectTimeout = 4000
                c.readTimeout = 4000
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("X-Show-Token", show.token)
                c.outputStream.use { it.write(m.toString().toByteArray()) }
                c.responseCode
                c.disconnect()
            } catch (e: Exception) {
                buzz(longArrayOf(0, 40, 40, 40, 40, 40))     // did not reach the box
            }
        }.start()
    }

    /* ---------------- feel and see ---------------- */
    private fun buzz(pattern: LongArray) {
        val v: Vibrator = if (Build.VERSION.SDK_INT >= 31) {
            (getSystemService(VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(VIBRATOR_SERVICE) as Vibrator
        }
        v.vibrate(VibrationEffect.createWaveform(pattern, -1))
    }

    private fun channels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(LINK, "Show box link", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(
            NotificationChannel(MSGS, "Director's messages", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(false)          // the radio vibrates its own patterns
                setSound(null, null)            // silent, like a radio on an earpiece
            }
        )
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun note(text: String): Notification {
        val leave = PendingIntent.getService(
            this, 1, Intent(this, RadioService::class.java).setAction(ACTION_LEAVE), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, LINK)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Crew Radio")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openApp())
            .addAction(Notification.Action.Builder(null as Icon?, "Leave show", leave).build())
            .build()
    }

    private fun update(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTE_ID, note(text))
    }

    private fun alert(title: String, text: String) {
        if (MainActivity.visible) return                     // the page is already showing it
        val n = Notification.Builder(this, MSGS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        getSystemService(NotificationManager::class.java).notify(alertId++, n)
        if (alertId > 160) alertId = 100
    }
}
