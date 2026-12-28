// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.security.auth.x500.X500Principal

/**
 * PC link (3.3): the PC controls over Wi-Fi without USB or wireless debugging.
 *
 * Pairing needs ADB once (LINK_PAIR in [AdbReceiver]), so someone who only holds the phone or knows the PIN can't
 * pair a PC of their own. The PC makes a random 256-bit token and sends only its SHA-256, which is all the phone
 * keeps; the phone answers with the fingerprint of its TLS certificate (key in the Android Keystore). From then on
 * the PC checks that fingerprint before it sends the token, inside TLS.
 *
 * One request per connection, one JSON line each way:
 *   {"token": "<hex>", "action": "LIMIT_SET", "extras": {"pkg": "com.x.y", "minutes": 30}}  →  {"ok": true, "data": "…"}
 * Only the actions of [AdbReceiver] plus a few read-only ones: never a shell, never pairing.
 */
object PcLink {
    const val PORT = 47600
    const val SERVICE = "_deviceguard._tcp"
    private const val ALIAS = "deviceguard_link_v1"
    private const val MAX_REQUEST = 8 * 1024
    private const val MAX_PCS = 5
    private const val K_PCS = "linkPcs" // set of "<sha256 of token>|<PC name>"
    private const val K_ID = "linkId"

    /** PC-only settings: never exported or imported with a profile. */
    val KEYS = setOf(K_PCS, K_ID)

    private val HEX64 = Regex("[0-9a-f]{64}")

    fun on(c: Context) = Prefs.getSet(c, K_PCS).isNotEmpty()
    fun pcs(c: Context): List<String> = Prefs.getSet(c, K_PCS).map { it.substringAfter('|') }.sorted()

    fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** The stored entry whose token hash is [tokenHash]; compares every entry in constant time. */
    fun match(entries: Set<String>, tokenHash: String): String? {
        var found: String? = null
        for (e in entries) {
            if (MessageDigest.isEqual(e.substringBefore('|').toByteArray(), tokenHash.toByteArray())) found = e
        }
        return found
    }

    // ---- pairing (ADB only) ----

    fun pair(c: Context, tokenHash: String?, pcName: String?): String {
        val hash = tokenHash?.lowercase() ?: ""
        if (!HEX64.matches(hash)) return "Error: pair from DeviceGuard Desktop (Connect screen)."
        val name = pcName.orEmpty().filter { it.isLetterOrDigit() || it in " -_." }.trim().take(40).ifEmpty { "PC" }
        val others = Prefs.getSet(c, K_PCS).filterNot { it.substringAfter('|') == name } // pairing again replaces the old one
        if (others.size >= MAX_PCS) return "Error: $MAX_PCS PCs are already paired. Turn the link off first (LINK_OFF)."
        val cert = fingerprint()
        Prefs.updateSet(c, K_PCS) { set -> set.filterNot { it.substringAfter('|') == name }.toSet() + "$hash|$name" }
        GuardService.refresh(c)
        sync(c)
        val port = server?.localPort ?: return "Error: the link couldn't start on the phone."
        return "PC link ON for $name. id=${id(c)} port=$port cert=$cert host=${wifiAddress() ?: "-"} model=${Build.MODEL}"
    }

    fun off(c: Context): String {
        Prefs.setSet(c, K_PCS, emptySet())
        sync(c)
        GuardService.refresh(c)
        return "PC link OFF: every paired PC was removed."
    }

    private fun id(c: Context): String = Prefs.getStr(c, K_ID)
        ?: java.util.UUID.randomUUID().toString().replace("-", "").take(12).also { Prefs.setStr(c, K_ID, it) }

    private fun wifiAddress(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && it.name.startsWith("wlan") }
            .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()

    // ---- TLS key (Android Keystore: can't be copied off the phone) ----

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized
    private fun fingerprint(): String {
        var cert = keyStore().getCertificate(ALIAS)
        if (cert == null) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                        .setDigests(
                            KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256,
                            KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512,
                        )
                        .setCertificateSubject(X500Principal("CN=DeviceGuard"))
                        .build(),
                )
            }.generateKeyPair()
            cert = keyStore().getCertificate(ALIAS)
        }
        return sha256(cert.encoded)
    }

    // ---- server ----

    @Volatile private var server: SSLServerSocket? = null
    private var nsd: NsdManager.RegistrationListener? = null

    /** Starts or stops the server to match the settings. Called by GuardService and after pairing. */
    @Synchronized
    fun sync(c: Context) {
        val want = on(c) && Mdm(c).isOwner
        if (want && server == null) runCatching { start(c.applicationContext) }
        if (!want) stop(c)
    }

    @Synchronized
    fun stop(c: Context) {
        server?.let { s -> server = null; runCatching { s.close() } } // running requests still get their answer
        nsd?.let { l -> nsd = null; runCatching { c.getSystemService(NsdManager::class.java).unregisterService(l) } }
    }

    private fun start(c: Context) {
        fingerprint()
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keyStore(), null) }
        val tls = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
        val s = tls.serverSocketFactory.createServerSocket() as SSLServerSocket
        s.reuseAddress = true
        runCatching { s.bind(InetSocketAddress(PORT)) }.onFailure { s.bind(InetSocketAddress(0)) } // port taken: any, announced below
        server = s
        // Few threads and a short queue: strangers on the Wi-Fi can't pile up work.
        val pool = ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS, LinkedBlockingQueue(8)).apply { allowCoreThreadTimeOut(true) }
        Thread({
            while (server === s) {
                val sock = try { s.accept() as SSLSocket } catch (e: Exception) {
                    if (server !== s || s.isClosed) break
                    Thread.sleep(500); continue
                }
                try { pool.execute { sock.use { runCatching { serve(c, it) } } } } catch (e: Exception) { close(sock) }
            }
            pool.shutdown()
        }, "pc-link").apply { isDaemon = true }.start()
        announce(c, s.localPort)
    }

    private fun close(s: Socket) { runCatching { s.close() } }

    /** Lets the PC find the phone when its IP address changes. */
    private fun announce(c: Context, port: Int) {
        val info = NsdServiceInfo().apply { serviceName = "DeviceGuard-${id(c)}"; serviceType = SERVICE; setPort(port) }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        }
        nsd = l
        runCatching { c.getSystemService(NsdManager::class.java).registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }
    }

    private fun serve(c: Context, s: SSLSocket) {
        val peer = s.inetAddress
        if (!peer.isSiteLocalAddress && !peer.isLinkLocalAddress && !peer.isLoopbackAddress) return // local network only
        s.soTimeout = 5_000
        val req = JSONObject(readLine(s) ?: return)
        val pc = match(Prefs.getSet(c, K_PCS), sha256(req.optString("token").toByteArray()))
        val res = JSONObject()
        if (pc == null) res.put("ok", false).put("data", "This PC isn't paired with the phone any more. Pair it again.")
        else {
            val data = try { run(c, req.optString("action"), req.optJSONObject("extras") ?: JSONObject(), pc) }
            catch (e: Exception) { "Error: ${e.message ?: e.javaClass.simpleName}" }
            res.put("ok", true).put("data", data)
        }
        s.outputStream.apply { write((res.toString() + "\n").toByteArray()); flush() }
    }

    /** One line, at most [MAX_REQUEST] bytes; null if longer or cut off. */
    private fun readLine(s: SSLSocket): String? {
        val inp = s.inputStream.buffered()
        val out = ByteArrayOutputStream()
        while (true) {
            val b = inp.read()
            if (b < 0 || out.size() >= MAX_REQUEST) return null
            if (b == '\n'.code) return out.toString("UTF-8")
            out.write(b)
        }
    }

    private fun run(c: Context, action: String, x: JSONObject, pc: String): String = when (action) {
        "PING" -> "ok"
        "INFO" -> info(c)
        "PACKAGES" -> c.packageManager.getInstalledPackages(0).joinToString("\n") { "package:${it.packageName}" }
        "RESET_PIN" -> { Session.resetCredentials(c); PinResetReceiver.DONE }
        "LINK_REMOVE" -> {
            Prefs.updateSet(c, K_PCS) { it - pc }
            sync(c); GuardService.refresh(c)
            "This PC was removed from the phone's PC link."
        }
        in AdbReceiver.ACTIONS - AdbReceiver.LINK_PAIR -> {
            val i = Intent()
            for (k in x.keys()) when (val v = x.get(k)) {
                is Int -> i.putExtra(k, v)
                is String -> i.putExtra(k, v)
            }
            AdbReceiver.handle(c, action, i)
        }
        else -> "Error: unknown command. Update DeviceGuard on the phone."
    }

    /** The same text as the desktop app's ADB probe, so it is read the same way. */
    private fun info(c: Context): String {
        val v = c.packageManager.getPackageInfo(c.packageName, 0)
        return listOf(
            Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, Build.VERSION.SDK_INT.toString(), "@@",
            "package:${c.packageName}", "@@", "versionCode=${v.longVersionCode}", "versionName=${v.versionName}", "@@",
            if (Mdm(c).isOwner) "admin=${c.packageName}/.AdminReceiver,DeviceOwner" else "no owners",
        ).joinToString("\n")
    }
}
