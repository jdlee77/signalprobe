package gov.oregon.odem.signalprobe

import java.io.File
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/**
 * A throwaway certificate authority, TAK server certificate and phone certificate, made with the
 * JDK's keytool, so tests can run a real TLS TAK server on this machine.
 */
class TakTestCerts(val dir: File) {
    val password = "atakatak"
    val ca = File(dir, "ca.p12")
    val caCert = File(dir, "ca.pem")
    val server = File(dir, "server.p12")
    val trust = File(dir, "truststore.p12")
    val client = File(dir, "client.p12")

    init {
        dir.mkdirs()
        keytool("-genkeypair", "-alias", "ca", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=Test TAK CA",
            "-ext", "bc:c", "-validity", "30", "-storetype", "PKCS12", "-keystore", ca.path, "-storepass", password)
        keytool("-exportcert", "-rfc", "-alias", "ca", "-keystore", ca.path, "-storepass", password, "-file", caCert.path)
        keytool("-importcert", "-noprompt", "-alias", "ca", "-file", caCert.path, "-storetype", "PKCS12",
            "-keystore", trust.path, "-storepass", password)
        signed(server, "server", "CN=localhost", "san=dns:localhost,ip:127.0.0.1")
        signed(client, "client", "CN=drivephone1", null)
    }

    private fun signed(store: File, alias: String, dname: String, ext: String?) {
        keytool("-genkeypair", "-alias", alias, "-keyalg", "RSA", "-keysize", "2048", "-dname", dname, "-validity", "30",
            "-storetype", "PKCS12", "-keystore", store.path, "-storepass", password)
        val req = File(dir, "$alias.csr"); val cer = File(dir, "$alias.cer")
        keytool("-certreq", "-alias", alias, "-keystore", store.path, "-storepass", password, "-file", req.path)
        signCsr(req, cer, ext)
        keytool("-importcert", "-noprompt", "-alias", "ca", "-file", caCert.path, "-keystore", store.path, "-storepass", password)
        keytool("-importcert", "-alias", alias, "-file", cer.path, "-keystore", store.path, "-storepass", password)
    }

    /** Signs a certificate request with the test authority, as a TAK server does at enrollment. */
    fun signCsr(req: File, out: File, ext: String? = null) {
        val args = mutableListOf("-gencert", "-alias", "ca", "-keystore", ca.path, "-storepass", password,
            "-infile", req.path, "-outfile", out.path, "-validity", "30", "-rfc")
        if (ext != null) args += listOf("-ext", ext)
        keytool(*args.toTypedArray())
    }

    /** TLS for the test server: its own certificate, and it requires phones signed by the test authority. */
    fun serverContext(): SSLContext {
        val ks = KeyStore.getInstance("PKCS12").apply { server.inputStream().use { load(it, password.toCharArray()) } }
        val ts = KeyStore.getInstance("PKCS12").apply { trust.inputStream().use { load(it, password.toCharArray()) } }
        return SSLContext.getInstance("TLS").apply {
            init(KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, password.toCharArray()) }.keyManagers,
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ts) }.trustManagers, null)
        }
    }

    companion object {
        fun keytool(vararg args: String) {
            val exe = File(System.getProperty("java.home"), "bin/keytool").path
            val p = ProcessBuilder(listOf(exe) + args).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            check(p.waitFor(60, TimeUnit.SECONDS) && p.exitValue() == 0) { "keytool ${args.first()} failed: $out" }
        }
    }
}
