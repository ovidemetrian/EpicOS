package com.mediacontentdelivery.epicradio

import android.content.Context
import android.net.http.SslCertificate
import android.os.Build
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory

/** One show: where the box is, who I am on it (token), and the box's own certificate authority. */
data class Show(val base: String, val token: String, val caPem: String)

/**
 * Trust only this show box. Each box makes its own certificate authority on first boot;
 * the personal QR code carries its fingerprint, so the phone pins it without any "trust step".
 */
object BoxTrust {
    private const val PREFS = "epic.radio"

    fun load(ctx: Context): Show? {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val base = p.getString("base", null) ?: return null
        val token = p.getString("token", null) ?: return null
        val ca = p.getString("ca", null) ?: return null
        return Show(base, token, ca)
    }

    fun save(ctx: Context, s: Show) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("base", s.base).putString("token", s.token).putString("ca", s.caPem).apply()
    }

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun parse(pem: String): X509Certificate =
        CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(pem.toByteArray())) as X509Certificate

    fun fingerprint(c: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(c.encoded).joinToString("") { "%02X".format(it) }

    /** The box hands out its CA on the plain-HTTP trust port (8080). The caller checks the fingerprint. */
    fun fetchCa(host: String, port: Int = 8080): String {
        val c = URL("http", host, port, "/ca.crt").openConnection() as HttpURLConnection
        c.connectTimeout = 5000
        c.readTimeout = 5000
        try {
            if (c.responseCode != 200) throw IllegalStateException("box answered ${c.responseCode}")
            return c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
    }

    /** HTTPS that trusts this box's CA and nothing else. */
    fun socketFactory(caPem: String): SSLSocketFactory {
        val ks = KeyStore.getInstance(KeyStore.getDefaultType())
        ks.load(null, null)
        ks.setCertificateEntry("showbox", parse(caPem))
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(ks)
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, tmf.trustManagers, null)
        return ctx.socketFactory
    }

    /** WebView: accept the box's server certificate only if the pinned CA signed it and it is in date. */
    fun signedByCa(cert: SslCertificate?, caPem: String): Boolean {
        if (cert == null) return false
        return try {
            val x: X509Certificate = if (Build.VERSION.SDK_INT >= 29) {
                cert.x509Certificate ?: return false
            } else {
                val der = SslCertificate.saveState(cert).getByteArray("x509-certificate") ?: return false
                CertificateFactory.getInstance("X.509")
                    .generateCertificate(ByteArrayInputStream(der)) as X509Certificate
            }
            x.checkValidity()
            x.verify(parse(caPem).publicKey)
            true
        } catch (e: Exception) {
            false
        }
    }
}
