package gov.oregon.odem.signalprobe

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.UUID
import java.util.zip.ZipInputStream
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * How this phone reaches the TAK server (CONTEXT.md: Live Feed). Set up once by importing the
 * connection data package a TAK admin makes for ATAK: a zip holding a .pref file (server address)
 * and certificate files. Two kinds exist:
 *  - with a client certificate: ready to use;
 *  - enrollment ("Quick Connect"): only the server's certificate; the phone signs in once with a
 *    username and password and the server issues its certificate (port 8446).
 * Plain Kotlin and javax only, so it runs in unit tests.
 */
data class TakConfig(
    val host: String,
    val port: Int,
    /** "ssl" (normal, port 8089) or "tcp" (unencrypted, lab servers only). */
    val protocol: String,
    val description: String,
    /** Server certificate store (PKCS#12) file name inside the setup folder, or null to trust the phone's built-in list. */
    val trustFile: String?,
    val trustPassword: String?,
    /** This phone's certificate (PKCS#12), or null until enrollment. */
    val clientFile: String?,
    val clientPassword: String?,
    /** True when the package asks for a username and password to get a certificate. */
    val enroll: Boolean,
    val enrollPort: Int = 8446,
    val mission: String = DEFAULT_MISSION,
    val account: String? = null,
    /** The server's web and mission service (Data Sync), which takes this phone's certificate. */
    val apiPort: Int = 8443,
    /**
     * The TAK channel (server group) the mission is made in, so the people in that channel see it in
     * Data Sync. Null: the account's own channels, as before.
     */
    val channel: String? = null,
) {
    val ready get() = protocol == "tcp" || clientFile != null

    fun toJson(): JSONObject = JSONObject().put("host", host).put("port", port).put("protocol", protocol)
        .put("description", description).put("trustFile", trustFile ?: JSONObject.NULL)
        .put("trustPassword", trustPassword ?: JSONObject.NULL).put("clientFile", clientFile ?: JSONObject.NULL)
        .put("clientPassword", clientPassword ?: JSONObject.NULL).put("enroll", enroll).put("enrollPort", enrollPort)
        .put("mission", mission).put("account", account ?: JSONObject.NULL).put("apiPort", apiPort)
        .put("channel", channel ?: JSONObject.NULL)

    companion object {
        /** The Data Sync mission when the Collection Profile names none. No spaces: TAK server tools refuse them in mission names. */
        const val DEFAULT_MISSION = "Drive-Test-Coverage"

        fun fromJson(o: JSONObject) = TakConfig(
            o.getString("host"), o.getInt("port"), o.getString("protocol"), o.optString("description"),
            o.str("trustFile"), o.str("trustPassword"), o.str("clientFile"), o.str("clientPassword"),
            o.optBoolean("enroll"), o.optInt("enrollPort", 8446), o.optString("mission", DEFAULT_MISSION), o.str("account"),
            o.optInt("apiPort", 8443), o.str("channel"),
        )
        private fun JSONObject.str(k: String) = if (isNull(k)) null else optString(k).ifEmpty { null }
    }
}

class TakSetupException(message: String) : Exception(message)

object TakSetup {
    private const val CONFIG = "tak.json"

    fun load(dir: File): TakConfig? = File(dir, CONFIG).takeIf { it.exists() }?.let {
        try { TakConfig.fromJson(JSONObject(it.readText())) } catch (_: Exception) { null }
    }

    fun save(dir: File, c: TakConfig) { dir.mkdirs(); File(dir, CONFIG).writeText(c.toJson().toString(2)) }

    fun remove(dir: File) { dir.listFiles()?.forEach { it.delete() } }

    /** This phone's device name to the TAK server: random, kept with the setup, names no one. */
    fun clientUid(dir: File): String {
        val f = File(dir, "client-uid")
        f.takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return ("signalprobe-" + UUID.randomUUID().toString().take(13)).also { dir.mkdirs(); f.writeText(it) }
    }

    /**
     * Reads a connection data package and stores what it needs in [dir] (app-private storage).
     * Throws [TakSetupException] with a plain-language reason when the zip is not one.
     */
    fun importPackage(zip: ByteArray, dir: File): TakConfig {
        val files = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zip)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (!e.isDirectory) files[e.name.substringAfterLast('/')] = z.readBytes()
            }
        }
        if (files.isEmpty()) throw TakSetupException("That file is not a zip, or it is empty.")
        val pref = files.entries.firstOrNull { it.key.endsWith(".pref", true) }?.value
            ?: throw TakSetupException("No .pref file inside. Ask your TAK admin for an ATAK connection package.")
        val entries = prefEntries(pref)

        val connect = entries["connectString0"]
            ?: throw TakSetupException("The package names no TAK server (connectString0 missing).")
        val parts = connect.split(':')
        if (parts.size != 3) throw TakSetupException("Unexpected server address \"$connect\".")
        val protocol = parts[2].lowercase()
        if (protocol == "quic") throw TakSetupException("This package uses QUIC, which Signal Probe doesn't support. Ask your TAK admin for an SSL (port 8089) connection.")
        if (protocol != "ssl" && protocol != "tcp") throw TakSetupException("Unsupported connection type \"${parts[2]}\".")

        fun fileFor(key: String): Pair<String, ByteArray>? = entries[key]?.substringAfterLast('/')?.let { n ->
            files[n]?.let { n to it } ?: throw TakSetupException("The package refers to $n but doesn't contain it.")
        }
        val trust = fileFor("caLocation0") ?: fileFor("caLocation")
        val client = fileFor("certificateLocation0") ?: fileFor("certificateLocation")
        val enroll = entries["enrollForCertificateWithTrust0"]?.toBoolean() == true || (client == null && protocol == "ssl")

        remove(dir); dir.mkdirs()
        trust?.let { File(dir, "trust.p12").writeBytes(it.second) }
        client?.let { File(dir, "client.p12").writeBytes(it.second) }
        val config = TakConfig(
            host = parts[0], port = parts[1].toIntOrNull() ?: throw TakSetupException("Bad port in \"$connect\"."),
            protocol = protocol,
            description = entries["description0"] ?: parts[0],
            trustFile = trust?.let { "trust.p12" },
            trustPassword = entries["caPassword0"] ?: entries["caPassword"],
            clientFile = client?.let { "client.p12" },
            clientPassword = entries["clientPassword0"] ?: entries["clientPassword"],
            enroll = enroll,
            // Some packages (e.g. qrtak's) name the account; it fills in the sign-in box.
            account = entries["username0"]?.takeIf { it.isNotBlank() },
        )
        // Fail now, not on the road, if a password is wrong or a file is damaged.
        config.trustFile?.let { keyStore(File(dir, it), config.trustPassword, "server certificate") }
        config.clientFile?.let { keyStore(File(dir, it), config.clientPassword, "phone certificate") }
        save(dir, config)
        return config
    }

    /** Every <entry key="...">value</entry> in an ATAK .pref file, from all its preference sections. */
    internal fun prefEntries(xml: ByteArray): Map<String, String> = try { TakXml.prefEntries(xml) } catch (_: TakXml.BadXml) {
        throw TakSetupException("The package's .pref file isn't a normal ATAK settings file. Ask your TAK admin for a new package.")
    }

    private fun keyStore(f: File, password: String?, what: String): KeyStore = try {
        KeyStore.getInstance("PKCS12").apply { f.inputStream().use { load(it, password?.toCharArray()) } }
    } catch (e: Exception) {
        throw TakSetupException("Could not open the $what (wrong password or damaged file).")
    }

    // ---------- TLS ----------

    /**
     * A TLS context that presents this phone's certificate and trusts the package's server
     * certificate, falling back to the phone's built-in list (servers with a public certificate).
     */
    fun sslContext(dir: File, c: TakConfig): SSLContext {
        val kms = c.clientFile?.let { f ->
            KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(keyStore(File(dir, f), c.clientPassword, "phone certificate"), c.clientPassword?.toCharArray())
            }.keyManagers
        }
        return SSLContext.getInstance("TLS").apply { init(kms, arrayOf(trustManager(dir, c)), SecureRandom()) }
    }

    private fun pinnedTrust(dir: File, c: TakConfig): X509TrustManager? = c.trustFile?.let { f ->
        val ks = keyStore(File(dir, f), c.trustPassword, "server certificate")
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
            .trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private fun systemTrust(): X509TrustManager =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
            .trustManagers.filterIsInstance<X509TrustManager>().first()

    /** Never skips checks: the package's own authority first, then the phone's built-in list. */
    @android.annotation.SuppressLint("CustomX509TrustManager")
    private fun trustManager(dir: File, c: TakConfig): X509TrustManager {
        val pinned = pinnedTrust(dir, c)
        val system = systemTrust()
        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = system.checkClientTrusted(chain, authType)
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                if (pinned != null) try { pinned.checkServerTrusted(chain, authType); return } catch (_: Exception) {}
                system.checkServerTrusted(chain, authType)
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = ((pinned?.acceptedIssuers?.toList() ?: emptyList()) + system.acceptedIssuers.toList()).toTypedArray()
        }
    }

    /**
     * TAK servers often use certificates that don't name the address phones use. A server whose
     * certificate comes from the admin's own package is trusted by that alone; a server trusted
     * only through the phone's built-in list must also match its name, as on the web.
     */
    fun serverNameOk(dir: File, c: TakConfig, host: String, session: SSLSession): Boolean {
        if (HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session)) return true
        val pinned = pinnedTrust(dir, c) ?: return false
        return try {
            @Suppress("UNCHECKED_CAST")
            pinned.checkServerTrusted(session.peerCertificates.map { it as X509Certificate }.toTypedArray(), "RSA"); true
        } catch (_: Exception) { false }
    }

    // ---------- Setting up from a QR code ----------

    /** The certificate a server presented, and whether the phone's built-in list already trusts it. */
    class ServerCert(val chain: List<X509Certificate>, val trusted: Boolean) {
        /** SHA-256 of the server's own certificate, as "AB:CD:…", for the TAK admin to confirm. */
        val fingerprint: String get() = fingerprint(chain.first())
        /** The name the certificate was issued to. */
        val name: String get() = chain.first().subjectX500Principal.name
            .split(',').map { it.trim() }.firstOrNull { it.startsWith("CN=") }?.removePrefix("CN=") ?: chain.first().subjectX500Principal.name
    }

    fun fingerprint(cert: X509Certificate): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }

    /**
     * Connects to [host]:[port] and reads its certificate. A server the phone already trusts (a public
     * certificate that names this server) needs no question. Otherwise the chain is returned so the
     * person can compare its fingerprint with what the TAK admin gives them, before anything is sent.
     */
    fun serverCertificate(host: String, port: Int): ServerCert {
        fun socket(ctx: SSLContext): javax.net.ssl.SSLSocket {
            val raw = java.net.Socket()
            try { raw.connect(java.net.InetSocketAddress(host, port), 10_000) } catch (e: Exception) {
                raw.close(); throw TakSetupException("Could not reach $host on port $port. Check the phone's data connection, or ask your TAK admin whether that port is open.")
            }
            raw.soTimeout = 10_000
            return (ctx.socketFactory.createSocket(raw, host, port, true) as javax.net.ssl.SSLSocket)
        }
        // 1. The phone's own list, with the name checked as a browser would.
        try {
            socket(SSLContext.getInstance("TLS").apply { init(null, arrayOf(systemTrust()), SecureRandom()) }).use { s ->
                s.sslParameters = s.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                s.startHandshake()
                return ServerCert(s.session.peerCertificates.map { it as X509Certificate }, trusted = true)
            }
        } catch (e: TakSetupException) { throw e } catch (_: Exception) { }
        // 2. Not trusted: record what it presents, and refuse the connection.
        val seen = RecordingTrust()
        try {
            socket(SSLContext.getInstance("TLS").apply { init(null, arrayOf(seen), SecureRandom()) }).use { it.startHandshake() }
        } catch (e: TakSetupException) { throw e } catch (_: Exception) { }
        val chain = seen.chain ?: throw TakSetupException("$host on port $port didn't answer as a secure TAK server.")
        return ServerCert(chain, trusted = false)
    }

    /** Records the server's certificates and always refuses them: it only looks. */
    @android.annotation.SuppressLint("CustomX509TrustManager")
    private class RecordingTrust : X509TrustManager {
        @Volatile var chain: List<X509Certificate>? = null
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw java.security.cert.CertificateException("not used")
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            this.chain = chain.toList()
            throw java.security.cert.CertificateException("recorded, not trusted")
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    /** A new, not yet signed-in setup for a server named by a QR code, in [dir] (emptied first). */
    fun fromCode(dir: File, host: String, port: Int, protocol: String, description: String, username: String?): TakConfig {
        remove(dir); dir.mkdirs()
        val c = TakConfig(host, port, protocol, description, null, null, null, null, enroll = protocol == "ssl", account = username)
        save(dir, c)
        return c
    }

    /** Trusts [cert]'s chain for this setup from now on (after the person confirmed its fingerprint). */
    fun trustServer(dir: File, c: TakConfig, cert: ServerCert): TakConfig {
        var trustFile = c.trustFile; var trustPw = c.trustPassword
        val ts = KeyStore.getInstance("PKCS12").apply {
            if (trustFile != null) File(dir, trustFile).inputStream().use { load(it, trustPw?.toCharArray()) } else load(null, null)
            cert.chain.forEachIndexed { i, x -> setCertificateEntry("confirmed-$i", x) }
        }
        trustPw = trustPw ?: UUID.randomUUID().toString()
        trustFile = trustFile ?: "trust.p12"
        File(dir, trustFile).outputStream().use { ts.store(it, trustPw.toCharArray()) }
        return c.copy(trustFile = trustFile, trustPassword = trustPw).also { save(dir, it) }
    }

    /** Most a connection package may be; real ones are a few KB. */
    const val MAX_PACKAGE_BYTES = 20 * 1024 * 1024

    /**
     * Downloads a connection package over https. [confirmed] is the server's certificate when the person
     * confirmed its fingerprint because the phone doesn't trust it on its own.
     */
    fun download(url: String, confirmed: ServerCert?): ByteArray {
        val conn = URL(url).openConnection() as? HttpsURLConnection ?: throw TakSetupException("The package link must start with https://.")
        if (confirmed != null && !confirmed.trusted) {
            val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null); confirmed.chain.forEachIndexed { i, x -> setCertificateEntry("confirmed-$i", x) }
            }
            val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
                .trustManagers.filterIsInstance<X509TrustManager>().first()
            conn.sslSocketFactory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), SecureRandom()) }.socketFactory
            // The person confirmed this exact certificate, so its name doesn't also have to match.
            conn.setHostnameVerifier { _, s -> s.peerCertificates.firstOrNull() == confirmed.chain.first() }
        }
        conn.connectTimeout = 10_000; conn.readTimeout = 30_000
        conn.instanceFollowRedirects = false
        try {
            when (val code = conn.responseCode) {
                200 -> {}
                401, 403 -> throw TakSetupException("That link needs a sign-in. Ask your TAK admin for a package link that opens without one.")
                404 -> throw TakSetupException("No package at that link (it may have expired). Ask your TAK admin for a new code.")
                in 300..399 -> throw TakSetupException("That link points somewhere else. Ask your TAK admin for the package's direct link.")
                else -> throw TakSetupException("The package server answered $code.")
            }
            val out = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_PACKAGE_BYTES) throw TakSetupException("That file is too big to be a TAK connection package.")
                }
            }
            return out.toByteArray()
        } catch (e: TakSetupException) { throw e } catch (e: javax.net.ssl.SSLException) {
            throw TakSetupException("Couldn't open a secure connection to the package server.")
        } catch (e: java.io.IOException) {
            throw TakSetupException("Couldn't download the package: ${e.javaClass.simpleName}.")
        } finally { conn.disconnect() }
    }

    /** Moves a finished setup from [from] into [to], replacing what was there. */
    fun replace(from: File, to: File) {
        remove(to); to.mkdirs()
        from.listFiles()?.forEach { f -> f.copyTo(File(to, f.name), overwrite = true) }
        remove(from); from.delete()
    }

    // ---------- Enrollment ----------

    /**
     * Signs in once with the TAK account's username and password and stores the certificate the
     * server issues. Uses the TAK server's certificate enrollment service (port 8446).
     */
    fun enroll(dir: File, c: TakConfig, username: String, password: String, clientUid: String = clientUid(dir)): TakConfig {
        val ctx = sslContext(dir, c.copy(clientFile = null))
        val auth = "Basic " + Base64.getEncoder().encodeToString("$username:$password".toByteArray())
        fun open(path: String): HttpsURLConnection {
            val conn = URL("https://${c.host}:${c.enrollPort}$path").openConnection() as HttpsURLConnection
            conn.sslSocketFactory = ctx.socketFactory
            conn.setHostnameVerifier { h, s -> serverNameOk(dir, c, h, s) }
            conn.connectTimeout = 10_000; conn.readTimeout = 20_000
            conn.setRequestProperty("Authorization", auth)
            return conn
        }

        val cfg = open("/Marti/api/tls/config")
        val names = when (val code = cfg.responseCode) {
            200 -> nameEntries(cfg.inputStream.use { it.readBytes() })
            401, 403 -> throw TakSetupException("The TAK server did not accept that username and password.")
            else -> throw TakSetupException("The TAK server's sign-in service answered $code.")
        }

        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val csr = Csr.build(names + ("CN" to username), keys.public.encoded, keys.private)
        val post = open("/Marti/api/tls/signClient/v2?clientUid=$clientUid&version=signalprobe")
        post.requestMethod = "POST"; post.doOutput = true
        post.setRequestProperty("Content-Type", "text/plain")
        post.setRequestProperty("Accept", "application/json")
        post.outputStream.use { it.write(Base64.getEncoder().encode(csr)) }
        val body = when (val code = post.responseCode) {
            200 -> JSONObject(post.inputStream.use { String(it.readBytes()) })
            401, 403 -> throw TakSetupException("The TAK server did not accept that username and password.")
            else -> throw TakSetupException("The TAK server could not issue a certificate (answer $code).")
        }

        val cf = CertificateFactory.getInstance("X.509")
        fun cert(b64: String) = cf.generateCertificate(ByteArrayInputStream(Base64.getMimeDecoder().decode(b64))) as X509Certificate
        val signed = cert(body.optString("signedCert").ifEmpty { throw TakSetupException("The TAK server sent no certificate.") })
        val cas = body.keys().asSequence().filter { it.startsWith("ca") }.sorted().map { cert(body.getString(it)) }.toList()
        val chain = listOf(signed) + cas

        val pw = UUID.randomUUID().toString()
        val ks = KeyStore.getInstance("PKCS12").apply { load(null, null); setKeyEntry("client", keys.private, pw.toCharArray(), chain.toTypedArray()) }
        File(dir, "client.p12").outputStream().use { ks.store(it, pw.toCharArray()) }

        // Keep the server's own certificate authority too, so the main connection trusts it.
        var trustFile = c.trustFile; var trustPw = c.trustPassword
        if (cas.isNotEmpty()) {
            val ts = KeyStore.getInstance("PKCS12").apply {
                if (trustFile != null) File(dir, trustFile).inputStream().use { load(it, trustPw?.toCharArray()) } else load(null, null)
                cas.forEachIndexed { i, ca -> setCertificateEntry("enrolled-ca-$i", ca) }
            }
            trustPw = trustPw ?: UUID.randomUUID().toString()
            trustFile = "trust.p12"
            File(dir, trustFile).outputStream().use { ts.store(it, trustPw.toCharArray()) }
        }
        val done = c.copy(clientFile = "client.p12", clientPassword = pw, trustFile = trustFile, trustPassword = trustPw, account = username)
        save(dir, done)
        return done
    }

    /** The certificate name fields the server requires, e.g. O and OU, in the order it gives them. */
    internal fun nameEntries(xml: ByteArray): List<Pair<String, String>> {
        val entries = try { TakXml.nameEntries(xml) } catch (_: TakXml.BadXml) {
            throw TakSetupException("The TAK server's sign-in service sent settings this app can't read.")
        }
        return entries.filter { it.first.isNotEmpty() && it.first.uppercase() != "CN" }
    }
}

/** A PKCS#10 certificate request, written by hand because Android has no public API for one. */
internal object Csr {
    private val oids = mapOf("CN" to "2.5.4.3", "C" to "2.5.4.6", "L" to "2.5.4.7", "ST" to "2.5.4.8", "O" to "2.5.4.10", "OU" to "2.5.4.11")

    fun build(names: List<Pair<String, String>>, publicKeyInfo: ByteArray, key: PrivateKey): ByteArray {
        val subject = seq(names.filter { it.first.uppercase() in oids }.map { (k, v) ->
            val value = if (k.uppercase() == "C") tlv(0x13, v.toByteArray()) else tlv(0x0C, v.toByteArray(Charsets.UTF_8))
            tlv(0x31, seq(oid(oids.getValue(k.uppercase())), value))
        })
        val info = seq(tlv(0x02, byteArrayOf(0)), subject, publicKeyInfo, byteArrayOf(0xA0.toByte(), 0))
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(key); update(info) }.sign()
        val alg = seq(oid("1.2.840.113549.1.1.11"), byteArrayOf(0x05, 0))
        return seq(info, alg, tlv(0x03, byteArrayOf(0) + sig))
    }

    private fun seq(vararg parts: ByteArray) = tlv(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })
    private fun seq(parts: List<ByteArray>) = seq(*parts.toTypedArray())

    fun tlv(tag: Int, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val n = body.size
        when {
            n < 0x80 -> out.write(n)
            n < 0x100 -> { out.write(0x81); out.write(n) }
            n < 0x10000 -> { out.write(0x82); out.write(n shr 8); out.write(n and 0xFF) }
            else -> { out.write(0x83); out.write(n shr 16); out.write(n shr 8 and 0xFF); out.write(n and 0xFF) }
        }
        out.write(body)
        return out.toByteArray()
    }

    private fun oid(dotted: String): ByteArray {
        val p = dotted.split('.').map { it.toLong() }
        val out = ByteArrayOutputStream()
        out.write((p[0] * 40 + p[1]).toInt())
        for (v in p.drop(2)) {
            val groups = mutableListOf<Int>()
            var x = v
            do { groups += (x and 0x7F).toInt(); x = x shr 7 } while (x > 0)
            groups.reversed().forEachIndexed { i, g -> out.write(if (i < groups.size - 1) g or 0x80 else g) }
        }
        return tlv(0x06, out.toByteArray())
    }
}
