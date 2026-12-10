package gov.oregon.odem.signalprobe

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.net.ssl.SSLServerSocket
import javax.xml.parsers.DocumentBuilderFactory

class TakSetupTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun pref(connect: String, extra: String = "") = """<?xml version='1.0' encoding='ASCII' standalone='yes'?>
        <preferences>
          <preference version="1" name="cot_streams">
            <entry key="count" class="class java.lang.Integer">1</entry>
            <entry key="description0" class="class java.lang.String">Test TAK</entry>
            <entry key="enabled0" class="class java.lang.Boolean">true</entry>
            <entry key="connectString0" class="class java.lang.String">$connect</entry>
            $extra
          </preference>
          <preference version="1" name="com.atakmap.app_preferences">
            <entry key="caLocation" class="class java.lang.String">/storage/emulated/0/atak/cert/truststore.p12</entry>
            <entry key="caPassword" class="class java.lang.String">atakatak</entry>
          </preference>
        </preferences>""".trimIndent()

    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { b ->
        ZipOutputStream(b).use { z -> files.forEach { (n, d) -> z.putNextEntry(ZipEntry(n)); z.write(d); z.closeEntry() } }
    }.toByteArray()

    /** A TLS CoT server on this machine; every message it receives lands in [got]. */
    private class FakeTakServer(certs: TakTestCerts, val greeting: String? = null, val hangUpAfterOne: Boolean = false) : AutoCloseable {
        val got = LinkedBlockingQueue<String>()
        /** Each connection's first message, which says who the connection is. */
        val hellos = LinkedBlockingQueue<String>()
        private val socket = (certs.serverContext().serverSocketFactory.createServerSocket(0) as SSLServerSocket).apply { needClientAuth = true }
        val port get() = socket.localPort
        init {
            Thread {
                try {
                    while (true) {
                        val s = socket.accept()
                        Thread {
                            try {
                                greeting?.let { s.getOutputStream().apply { write(it.toByteArray()); flush() } }
                                val text = StringBuilder(); val buf = ByteArray(4096); val inp = s.getInputStream()
                                while (true) {
                                    if (hangUpAfterOne && got.isNotEmpty()) { s.close(); break }   // after the first point
                                    val n = inp.read(buf); if (n < 0) break
                                    text.append(String(buf, 0, n))
                                    while (true) {
                                        val end = text.indexOf("</event>"); if (end < 0) break
                                        val msg = text.substring(0, end + 8); text.delete(0, end + 8)
                                        if (msg.contains("endpoint=\"*:-1:stcp\"")) hellos += msg else got += msg
                                    }
                                }
                            } catch (_: Exception) {}
                        }.start()
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true }.start()
        }
        override fun close() = socket.close()
    }

    @Test fun aPackageWithAPhoneCertificateIsReadyAndSendsOverTls() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        FakeTakServer(certs).use { server ->
            val pkg = zip(
                "MANIFEST/manifest.xml" to "<MissionPackageManifest/>".toByteArray(),
                "certs/config.pref" to pref("127.0.0.1:${server.port}:ssl", """
                    <entry key="certificateLocation0" class="class java.lang.String">cert/client.p12</entry>
                    <entry key="clientPassword0" class="class java.lang.String">atakatak</entry>""").toByteArray(),
                "certs/truststore.p12" to certs.trust.readBytes(),
                "certs/client.p12" to certs.client.readBytes(),
            )
            val dir = tmp.newFolder("tak")
            val c = TakSetup.importPackage(pkg, dir)
            assertTrue(c.ready)
            assertEquals("127.0.0.1", c.host); assertEquals("ssl", c.protocol); assertEquals("Test TAK", c.description)
            assertEquals(c, TakSetup.load(dir))

            val link = TakLink(dir, c)
            assertTrue(link.lastError ?: "", link.send(LiveFeed.testPoint("Drive Test", 44.94, -123.03).xml()))
            val msg = server.got.poll(10, TimeUnit.SECONDS)
            assertNotNull(msg)
            assertTrue(msg!!.contains("<dest mission=\"Drive Test\"/>"))
            // Before it, the connection said who it is: the phone's device name, already stale, at 0,0.
            val hello = server.hellos.poll(10, TimeUnit.SECONDS)!!
            assertTrue(hello.contains("uid=\"${TakSetup.clientUid(dir)}\""))
            assertTrue(hello.contains("<contact callsign=\"Signal Probe\" endpoint=\"*:-1:stcp\"/>"))
            val stamp = Regex("time=\"([^\"]+)\"").find(hello)!!.groupValues[1]
            assertTrue(hello.contains("stale=\"$stamp\""))
            assertTrue(hello.contains("lat=\"0.0\" lon=\"0.0\""))
            link.close()
        }
    }

    private fun readyLink(certs: TakTestCerts, port: Int): TakLink {
        val pkg = zip(
            "config.pref" to pref("127.0.0.1:$port:ssl", """
                <entry key="certificateLocation0" class="class java.lang.String">client.p12</entry>
                <entry key="clientPassword0" class="class java.lang.String">atakatak</entry>""").toByteArray(),
            "truststore.p12" to certs.trust.readBytes(),
            "client.p12" to certs.client.readBytes(),
        )
        val dir = tmp.newFolder()
        return TakLink(dir, TakSetup.importPackage(pkg, dir))
    }

    @Test fun aTestPointSeesTheServerAnswer() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        FakeTakServer(certs, greeting = "<event type=\"t-x-takp-v\"/>").use { server ->
            val check = readyLink(certs, server.port).check(LiveFeed.testPoint("Drive Test", 44.94, -123.03).xml(), 1_500)
            assertEquals(TakLink.Check(sent = true, stayedOpen = true, answered = true), check)
            val msg = server.got.poll(10, TimeUnit.SECONDS)!!
            assertTrue(msg.contains("<dest mission=\"Drive Test\"/>"))
            assertTrue(msg.contains("Signal Probe test point"))
        }
    }

    @Test fun aServerThatHangsUpAfterTheTestPointIsReported() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        FakeTakServer(certs, hangUpAfterOne = true).use { server ->
            // The fake server notices the message only on its next read, so send a second, tiny one.
            val link = readyLink(certs, server.port)
            val check = link.check(LiveFeed.testPoint("Drive Test", 44.94, -123.03).xml() + "<event/>", 5_000)
            assertTrue(check.sent)
            assertFalse(check.stayedOpen)
            assertTrue(TestPointReport.text(check, "Drive Test", 0).contains("closed the connection"))
        }
    }

    @Test fun theTestPointReportSaysWhereToLook() {
        val ok = TakLink.Check(sent = true, stayedOpen = true, answered = false)
        val mission = TestPointReport.text(ok, "Drive Test", 0)
        assertTrue(mission.contains("joined the Drive Test mission"))
        assertFalse(mission.contains("everyone"))
        assertFalse(mission.contains("minutes ago"))
        assertTrue(TestPointReport.text(ok, "Drive Test", 12).contains("12 minutes ago"))
        val inChannel = TestPointReport.text(ok, "Drive Test", 0, TestPointReport.Mission(false, null, listOf("Red")))
        assertTrue(inChannel.contains("The Drive Test mission is in channel Red. Only ATAK users in that channel see it"))
        val added = TestPointReport.text(ok, "Drive Test", 0, TestPointReport.Mission(created = true, error = null))
        assertTrue(added.contains("had no Drive Test mission, so this phone created it"))
        assertTrue(added.contains("open Data Sync, join Drive Test"))
        // The Success banner shows only when the point is in the mission.
        assertTrue(TestPointReport.success(ok, TestPointReport.Mission(created = false, error = null)))
        assertFalse(TestPointReport.success(ok, TestPointReport.Mission(created = false, error = "Nope.")))
        assertFalse(TestPointReport.success(ok, null))
        assertFalse(TestPointReport.success(ok.copy(stayedOpen = false), TestPointReport.Mission(created = false, error = null)))
        val refused = TestPointReport.text(ok, "Drive Test", 0, TestPointReport.Mission(created = false, error = "Nope."))
        assertTrue(refused.contains("was not added to the Drive Test mission: Nope."))
    }

    @Test fun aServerThePackageDoesNotVouchForIsRefused() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        val other = TakTestCerts(tmp.newFolder("other"))   // a different authority
        FakeTakServer(certs).use { server ->
            val pkg = zip(
                "config.pref" to pref("127.0.0.1:${server.port}:ssl", """
                    <entry key="certificateLocation0" class="class java.lang.String">client.p12</entry>
                    <entry key="clientPassword0" class="class java.lang.String">atakatak</entry>""").toByteArray(),
                "truststore.p12" to other.trust.readBytes(),
                "client.p12" to certs.client.readBytes(),
            )
            val dir = tmp.newFolder("tak")
            val link = TakLink(dir, TakSetup.importPackage(pkg, dir))
            assertFalse(link.send(LiveFeed.testPoint("Drive Test", 44.94, -123.03).xml()))
            assertNotNull(link.lastError)
        }
    }

    @Test fun badPackagesExplainWhatIsWrong() {
        val dir = tmp.newFolder("tak")
        fun reason(bytes: ByteArray) = try { TakSetup.importPackage(bytes, dir); fail(); "" } catch (e: TakSetupException) { e.message!! }
        assertTrue(reason("not a zip".toByteArray()).contains("not a zip"))
        assertTrue(reason(zip("a.txt" to "x".toByteArray())).contains(".pref"))
        assertTrue(reason(zip("c.pref" to pref("host:8089:ssl").toByteArray())).contains("truststore.p12"))
        val certs = TakTestCerts(tmp.newFolder("certs"))
        val wrongPw = zip("c.pref" to pref("host:8089:ssl").replace(">atakatak<", ">nope<").toByteArray(), "truststore.p12" to certs.trust.readBytes())
        assertTrue(reason(wrongPw).contains("wrong password"))
    }

    /**
     * Quick Connect: the package has only the server's certificate. Signing in sends a certificate
     * request that a real authority (keytool) signs, and the issued certificate then opens the CoT connection.
     */
    @Test fun enrollmentGetsACertificateThatTheServerAccepts() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        val requests = mutableListOf<String>()
        val goodAuth = "Basic " + Base64.getEncoder().encodeToString("drivephone1:secret".toByteArray())
        val https = MiniHttps(certs) { path, query, headers, body ->
            when (path) {
                "/Marti/api/tls/config" -> {
                    requests += "config"
                    if (headers["authorization"] != goodAuth) 401 to ByteArray(0)
                    else 200 to """<?xml version="1.0"?><ns2:certificateConfig xmlns:ns2="com.bbn.marti.config"><nameEntries>
                        <nameEntry name="O" value="Oregon"/><nameEntry name="OU" value="ODEM"/></nameEntries></ns2:certificateConfig>""".toByteArray()
                }
                "/Marti/api/tls/signClient/v2" -> {
                    requests += "sign $query"
                    val csr = File(certs.dir, "phone.csr")
                    csr.writeText("-----BEGIN NEW CERTIFICATE REQUEST-----\n" +
                        String(body).chunked(64).joinToString("\n") + "\n-----END NEW CERTIFICATE REQUEST-----\n")
                    val cer = File(certs.dir, "phone.cer")
                    certs.signCsr(csr, cer)
                    fun b64(f: File) = f.readText().lines().filter { !it.startsWith("-----") }.joinToString("")
                    200 to JSONObject().put("signedCert", b64(cer)).put("ca0", b64(certs.caCert)).toString().toByteArray()
                }
                else -> 404 to ByteArray(0)
            }
        }
        try {
            FakeTakServer(certs).use { server ->
                val pkg = zip("config.pref" to pref("127.0.0.1:${server.port}:ssl",
                    """<entry key="enrollForCertificateWithTrust0" class="class java.lang.Boolean">true</entry>""").toByteArray(),
                    "truststore.p12" to certs.trust.readBytes())
                val dir = tmp.newFolder("tak")
                val c = TakSetup.importPackage(pkg, dir).copy(enrollPort = https.port)
                assertFalse(c.ready); assertTrue(c.enroll)

                try { TakSetup.enroll(dir, c, "drivephone1", "wrong"); fail() } catch (e: TakSetupException) {
                    assertTrue(e.message!!.contains("username and password"))
                }

                val done = TakSetup.enroll(dir, c, "drivephone1", "secret")
                assertTrue(done.ready)
                assertEquals("drivephone1", done.account)
                assertFalse("password must not be stored", File(dir, "tak.json").readText().contains("secret"))
                assertTrue(requests.any { it.startsWith("sign clientUid=signalprobe-") })

                val link = TakLink(dir, TakSetup.load(dir)!!)
                assertTrue(link.lastError ?: "", link.send(LiveFeed.testPoint("Drive Test", 44.94, -123.03).xml()))
                assertNotNull(server.got.poll(10, TimeUnit.SECONDS))
                link.close()
            }
        } finally { https.close() }
    }

    /**
     * QR sign-in code with no package: the server's own certificate isn't trusted by the phone, so its
     * fingerprint is shown; once confirmed, sign-in and the CoT connection both work.
     */
    @Test fun qrSignInTrustsAConfirmedServerThenEnrolls() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        val https = MiniHttps(certs) { path, _, _, body ->
            when (path) {
                "/Marti/api/tls/config" -> 200 to """<?xml version="1.0"?><ns2:certificateConfig xmlns:ns2="com.bbn.marti.config"><nameEntries>
                    <nameEntry name="O" value="Test"/></nameEntries></ns2:certificateConfig>""".toByteArray()
                "/Marti/api/tls/signClient/v2" -> {
                    val csr = File(certs.dir, "phone.csr")
                    csr.writeText("-----BEGIN NEW CERTIFICATE REQUEST-----\n" + String(body).chunked(64).joinToString("\n") + "\n-----END NEW CERTIFICATE REQUEST-----\n")
                    val cer = File(certs.dir, "phone.cer"); certs.signCsr(csr, cer)
                    fun b64(f: File) = f.readText().lines().filter { !it.startsWith("-----") }.joinToString("")
                    200 to JSONObject().put("signedCert", b64(cer)).put("ca0", b64(certs.caCert)).toString().toByteArray()
                }
                else -> 404 to ByteArray(0)
            }
        }
        try {
            FakeTakServer(certs).use { server ->
                val code = TakQr.parse("tak://com.atakmap.app/enroll?host=127.0.0.1%3A${server.port}%3Assl&username=drivephone1&token=secret") as TakCode.SignIn
                val cert = TakSetup.serverCertificate(code.host, https.port)
                assertFalse("a self-made certificate isn't trusted by the phone's list", cert.trusted)
                assertEquals(95, cert.fingerprint.length)   // 32 bytes as AB:CD:…
                val dir = tmp.newFolder("tak-new")
                val c = TakSetup.fromCode(dir, code.host, code.port, code.protocol, code.host, code.username).copy(enrollPort = https.port)
                assertFalse(c.ready)
                // Without the person's confirmation, signing in is refused before any password is sent.
                try { TakSetup.enroll(dir, c, code.username!!, code.token!!); fail() } catch (_: Exception) {}
                val trusted = TakSetup.trustServer(dir, c, cert)
                val done = TakSetup.enroll(dir, trusted, code.username!!, code.token!!)
                assertTrue(done.ready)
                assertFalse("password must not be stored", File(dir, "tak.json").readText().contains("secret"))

                val live = tmp.newFolder("tak")
                File(live, "old.txt").writeText("old setup")
                TakSetup.replace(dir, live)
                assertFalse(File(live, "old.txt").exists()); assertFalse(dir.exists())
                val link = TakLink(live, TakSetup.load(live)!!)
                assertTrue(link.lastError ?: "", link.send(LiveFeed.testPoint("Drive Test", 44.94, -123.03).xml()))
                assertNotNull(server.got.poll(10, TimeUnit.SECONDS))
                link.close()
            }
        } finally { https.close() }
    }

    /** QR package code: the package downloads from a server whose certificate the person confirmed. */
    @Test fun qrPackageDownloadsFromAConfirmedServer() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        val pkg = zip("certs/config.pref" to pref("tak.example.org:8089:ssl", """
                <entry key="caLocation0" class="class java.lang.String">certs/caCert.p12</entry>
                <entry key="caPassword0" class="class java.lang.String">atakatak</entry>
                <entry key="username0" class="class java.lang.String">drivephone1</entry>
                <entry key="enrollForCertificateWithTrust0" class="class java.lang.Boolean">true</entry>""").toByteArray(),
            "certs/caCert.p12" to certs.trust.readBytes())
        val https = MiniHttps(certs) { path, _, _, _ ->
            when (path) { "/phone.zip" -> 200 to pkg; "/locked.zip" -> 401 to ByteArray(0); else -> 404 to ByteArray(0) }
        }
        try {
            val cert = TakSetup.serverCertificate("127.0.0.1", https.port)
            assertFalse(cert.trusted)
            val url = "https://127.0.0.1:${https.port}/phone.zip"
            // Not confirmed: the phone's own list refuses the server.
            try { TakSetup.download(url, null); fail() } catch (e: TakSetupException) { assertTrue(e.message!!.contains("secure connection")) }
            val c = TakSetup.importPackage(TakSetup.download(url, cert), tmp.newFolder("tak"))
            assertEquals("tak.example.org", c.host)
            assertTrue(c.enroll); assertFalse(c.ready)
            assertEquals("the package's username fills in the sign-in box", "drivephone1", c.account)
            try { TakSetup.download("https://127.0.0.1:${https.port}/locked.zip", cert); fail() } catch (e: TakSetupException) { assertTrue(e.message!!.contains("needs a sign-in")) }
            try { TakSetup.download("https://127.0.0.1:${https.port}/gone.zip", cert); fail() } catch (e: TakSetupException) { assertTrue(e.message!!.contains("expired")) }
        } finally { https.close() }
    }

    @Test fun nothingListeningIsExplained() {
        val free = java.net.ServerSocket(0).use { it.localPort }
        try { TakSetup.serverCertificate("127.0.0.1", free); fail() } catch (e: TakSetupException) { assertTrue(e.message!!.contains("Could not reach")) }
    }

    @Test fun quicPackagesAreExplained() {
        val dir = tmp.newFolder("tak")
        try { TakSetup.importPackage(zip("c.pref" to pref("tak.example.org:8090:quic").toByteArray()), dir); fail() }
        catch (e: TakSetupException) { assertTrue(e.message!!.contains("QUIC")) }
    }

    /** Just enough HTTPS server for the enrollment calls: one request per connection. */
    private class MiniHttps(certs: TakTestCerts, handle: (String, String?, Map<String, String>, ByteArray) -> Pair<Int, ByteArray>) : AutoCloseable {
        private val socket = certs.serverContext().serverSocketFactory.createServerSocket(0) as SSLServerSocket
        val port get() = socket.localPort
        init {
            Thread {
                try {
                    while (true) {
                        val s = socket.accept()
                        try {
                            val inp = java.io.BufferedInputStream(s.getInputStream())
                            fun line(): String { val b = StringBuilder(); while (true) { val c = inp.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) b.append(c.toChar()) }; return b.toString() }
                            val target = line().split(' ')[1]
                            val headers = mutableMapOf<String, String>()
                            while (true) { val h = line(); if (h.isEmpty()) break; headers[h.substringBefore(':').lowercase()] = h.substringAfter(':').trim() }
                            val body = ByteArray(headers["content-length"]?.toInt() ?: 0).also { var n = 0; while (n < it.size) n += inp.read(it, n, it.size - n) }
                            val (code, out) = handle(target.substringBefore('?'), target.substringAfter('?', "").ifEmpty { null }, headers, body)
                            val o = s.getOutputStream()
                            o.write("HTTP/1.1 $code X\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray()); o.write(out); o.flush()
                        } catch (_: Exception) {} finally { s.close() }
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true }.start()
        }
        override fun close() = socket.close()
    }

    @Test fun cotPointIsWellFormedAndNamesNoOne() {
        val xml = CotPoint("uid-1", 44.5, -123.25, 4.0, "#E20074", "SIM 1 T-Mobile · Weak", "Line 1\nA & B <c>",
            0L, 60_000L, "Drive Test", mapOf("serviceStatus" to "In Service")).xml()
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream())
        val event = doc.documentElement
        assertEquals("b-m-p-s-m", event.getAttribute("type"))
        assertEquals("1970-01-01T00:01:00.000Z", event.getAttribute("stale"))
        assertEquals("Line 1\nA & B <c>", doc.getElementsByTagName("remarks").item(0).textContent)
        assertEquals((0xFFE20074).toInt().toString(), (doc.getElementsByTagName("color").item(0) as org.w3c.dom.Element).getAttribute("argb"))
        assertEquals("Drive Test", (doc.getElementsByTagName("dest").item(0) as org.w3c.dom.Element).getAttribute("mission"))
        assertNull(doc.getElementsByTagName("takv").item(0))   // no device details
        assertEquals(0, doc.getElementsByTagName("uid").length) // no Droid/device uid element
    }

    @Test fun nameEntriesSkipTheCommonName() {
        val xml = """<certificateConfig><nameEntries><nameEntry name="O" value="TAK"/><nameEntry name="CN" value="x"/></nameEntries></certificateConfig>"""
        assertEquals(listOf("O" to "TAK"), TakSetup.nameEntries(xml.toByteArray()))
    }
}
