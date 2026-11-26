package com.mediacontentdelivery.epicradio

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.SslErrorHandler
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.integration.android.IntentIntegrator

/**
 * Crew Radio (Epic OS for Android).
 * Scan your personal code once; the phone pins the show box's certificate from the code,
 * then shows the same Crew Radio page the director designed, served by the box.
 */
class MainActivity : Activity() {

    companion object {
        @Volatile var visible = false
        @Volatile var instance: MainActivity? = null
    }

    private var web: WebView? = null
    private var status: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        instance = this
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        val show = BoxTrust.load(this)
        if (show == null) joinScreen() else openShow(show, first = false)
    }

    override fun onResume() {
        super.onResume()
        visible = true
        if (BoxTrust.load(this) == null && web != null) {       // "Leave show" from the notification
            WebStorage.getInstance().deleteAllData()
            web?.destroy(); web = null
            joinScreen()
        }
    }

    override fun onPause() { visible = false; super.onPause() }

    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        val w = web
        if (w != null && w.canGoBack()) w.goBack() else super.onBackPressed()
    }

    /* ---------------- join ---------------- */
    private fun joinScreen() {
        val pad = (24 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(Color.parseColor("#0D2A78"))
        }
        box.addView(TextView(this).apply {
            text = "Ep¡cOS"
            textSize = 40f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#F4B322"))
            gravity = Gravity.CENTER
        })
        box.addView(TextView(this).apply {
            text = "CREW RADIO"
            textSize = 16f
            letterSpacing = 0.2f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, pad)
        })
        status = TextView(this).apply {
            text = "1 · Join the show Wi-Fi.\n2 · Scan your personal code from the director's join sheet."
            textSize = 17f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, pad)
        }
        box.addView(status)
        box.addView(Button(this).apply {
            text = "SCAN MY CODE"
            textSize = 18f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#D97A06"))
            setOnClickListener { scan() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (64 * resources.displayMetrics.density).toInt()))
        box.addView(TextView(this).apply {
            text = "MADE BY OVI"
            textSize = 12f
            letterSpacing = 0.2f
            setTextColor(Color.parseColor("#9DB4F0"))
            gravity = Gravity.CENTER
            setPadding(0, pad, 0, 0)
        })
        setContentView(box)
    }

    private fun say(text: String) { status?.text = text }

    private fun scan() {
        IntentIntegrator(this)
            .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
            .setPrompt("Scan your personal Crew Radio code")
            .setBeepEnabled(false)
            .setOrientationLocked(false)
            .initiateScan()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val r = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (r != null) {
            r.contents?.let { joined(it) }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    private fun joined(text: String) {
        val u = try { Uri.parse(text) } catch (e: Exception) { null }
        val token = u?.getQueryParameter("t")
        val host = u?.host
        if (u == null || u.scheme != "https" || u.path != "/box/join" || token.isNullOrEmpty() || host.isNullOrEmpty()) {
            say("That isn't a Crew Radio code.\nScan your own code from the join sheet.")
            return
        }
        val port = if (u.port > 0) u.port else 443
        val want = u.getQueryParameter("fp")?.replace(":", "")?.uppercase()
        say("Connecting to the show box…")
        Thread {
            try {
                val pem = BoxTrust.fetchCa(host)
                val got = BoxTrust.fingerprint(BoxTrust.parse(pem))
                val show = Show("https://$host:$port", token, pem)
                runOnUiThread {
                    when {
                        want == null -> confirmTrust(show, got)        // older join sheet without a fingerprint
                        want == got -> { BoxTrust.save(this, show); openShow(show, first = true) }
                        else -> say("This box's certificate does not match your code.\nAsk the director for a new code.")
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { say("Can't reach the show box at $host.\nAre you on the show Wi-Fi?") }
            }
        }.start()
    }

    private fun confirmTrust(show: Show, fp: String) {
        AlertDialog.Builder(this)
            .setTitle("Trust this show box?")
            .setMessage("Fingerprint:\n" + fp.chunked(2).joinToString(":") +
                "\n\nIt should match the fingerprint on the box's trust page.")
            .setPositiveButton("Trust") { _, _ -> BoxTrust.save(this, show); openShow(show, first = true) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /* ---------------- on the show ---------------- */
    @SuppressLint("SetJavaScriptEnabled")
    private fun openShow(show: Show, first: Boolean) {
        RadioService.start(this)
        val w = WebView(this)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.webViewClient = object : WebViewClient() {
            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                if (BoxTrust.signedByCa(error.certificate, show.caPem)) handler.proceed() else handler.cancel()
            }
        }
        web?.destroy()
        web = w
        setContentView(w)
        w.loadUrl(
            if (first) show.base + "/box/join?t=" + Uri.encode(show.token)   // the box sets name, role and show, then opens the radio
            else show.base + "/radio.html"
        )
        if (first) afterJoin()
    }

    /** First join only: keep the radio awake, and offer to lock the phone to its role. */
    @SuppressLint("BatteryLife")
    private fun afterJoin() {
        val pm = getSystemService(PowerManager::class.java)
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            try {
                val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                startActivity(i)
            } catch (e: Exception) { }
        }
        AlertDialog.Builder(this)
            .setTitle("Lock this phone to Crew Radio?")
            .setMessage("Other apps stay out of the way during the show. To unlock: hold Back and Overview together.")
            .setPositiveButton("Lock") { _, _ -> try { startLockTask() } catch (e: Exception) { } }
            .setNegativeButton("Not now", null)
            .show()
    }

    /** Called by the radio service when the PTT key is used while the page is on screen. */
    fun pageAction(kind: String) {
        val js = "(function(k){var me={};try{me=JSON.parse(localStorage.getItem('radio.me')||'{}')}catch(e){}" +
            "if(k==='copy'){var b=document.getElementById('copyBtn');if(b&&!b.disabled)b.click();return;}" +
            "if(window.RadioLink)RadioLink.send({t:k,who:me.name,role:me.role,loc:me.loc});})('" + kind + "')"
        runOnUiThread { web?.evaluateJavascript(js, null) }
    }
}
