package gov.oregon.odem.signalprobe

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.BufferedInputStream
import java.net.Socket
import javax.net.ssl.SSLServerSocket
import java.util.concurrent.CopyOnWriteArrayList

class TakMissionTest {
    @get:Rule val tmp = TemporaryFolder()

    /** A pretend TAK mission service (port 8443): HTTPS that requires the phone's certificate. */
    private class FakeMissionService(certs: TakTestCerts, var exists: Boolean = false, val contentsCode: Int = 200, val subCode: Int = 201) : AutoCloseable {
        /** "METHOD path?query | Authorization | body" for every request. */
        val calls = CopyOnWriteArrayList<String>()
        /** The size of each uploaded file. */
        val uploads = CopyOnWriteArrayList<Int>()
        private val socket = (certs.serverContext().serverSocketFactory.createServerSocket(0) as SSLServerSocket).apply { needClientAuth = true }
        val port get() = socket.localPort
        init {
            Thread {
                try { while (true) { val s = socket.accept(); Thread { try { s.use { serve(it) } } catch (_: Exception) {} }.start() } } catch (_: Exception) {}
            }.apply { isDaemon = true }.start()
        }

        private fun serve(s: Socket) {
            val inp = BufferedInputStream(s.getInputStream())
            fun line(): String { val b = StringBuilder(); while (true) { val c = inp.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) b.append(c.toChar()) }; return b.toString() }
            val (method, target) = line().split(" ").let { it[0] to it[1] }
            val headers = generateSequence { line().takeIf { it.isNotEmpty() } }.associate { it.substringBefore(":").lowercase() to it.substringAfter(":").trim() }
            val body = ByteArray(headers["content-length"]?.toInt() ?: 0).also { var n = 0; while (n < it.size) n += inp.read(it, n, it.size - n) }.decodeToString()
            calls += "$method $target | ${headers["authorization"]} | " + (if (target.startsWith("/Marti/sync/")) "${body.length} chars" else body)
            val path = target.substringBefore("?")
            val (code, answer) = when {
                path == "/Marti/sync/upload" -> { uploads += body.length; 200 to """{"Hash":"hash${uploads.size}","Name":"x"}""" }
                method == "DELETE" -> 200 to "{}"
                path == "/Marti/api/groups/all" -> 200 to """{"data":[{"name":"Red","direction":"IN"},{"name":"Red","direction":"OUT"},{"name":"Blue","direction":"OUT"}]}"""
                method == "GET" -> if (exists) 200 to """{"data":[{"name":"Drive Test","groups":["Blue"]}]}""" else 404 to ""
                path.endsWith("/subscription") -> subCode to """{"data":{"token":"tok123"}}"""
                path.endsWith("/contents") -> contentsCode to "{}"
                else -> { exists = true; 201 to "{}" }
            }
            val bytes = answer.toByteArray()
            s.getOutputStream().apply {
                write("HTTP/1.1 $code X\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                write(bytes); flush()
            }
        }
        override fun close() = socket.close()
    }

    private fun setup(certs: TakTestCerts, apiPort: Int): Pair<File, TakConfig> {
        val dir = tmp.newFolder()
        certs.trust.copyTo(File(dir, "truststore.p12")); certs.client.copyTo(File(dir, "client.p12"))
        val c = TakConfig("127.0.0.1", 8089, "ssl", "Test TAK", "truststore.p12", certs.password, "client.p12", certs.password,
            enroll = false, apiPort = apiPort)
        return dir to c
    }

    @Test fun aMissingMissionIsCreatedJoinedAndGetsThePoint() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        FakeMissionService(certs).use { svc ->
            val (dir, c) = setup(certs, svc.port)
            val m = TakMission(dir, c, "Drive Test", clientUid = "signalprobe-abc")
            m.add(listOf("signalprobe-test-1"))
            assertTrue(m.created)
            val calls = svc.calls.map { it.substringBefore(" | ") }
            assertEquals(listOf(
                "GET /Marti/api/missions/Drive%20Test",
                "PUT /Marti/api/missions/Drive%20Test?creatorUid=signalprobe-abc&tool=public&description=" + java.net.URLEncoder.encode(TakMission.DESCRIPTION, "UTF-8").replace("+", "%20"),
                "PUT /Marti/api/missions/Drive%20Test/subscription?uid=signalprobe-abc",
                "PUT /Marti/api/missions/Drive%20Test/contents?creatorUid=signalprobe-abc",
            ), calls)
            val add = svc.calls.last().split(" | ")
            assertEquals("Bearer tok123", add[1])
            assertEquals(listOf("signalprobe-test-1"), JSONObject(add[2]).getJSONArray("uids").let { a -> List(a.length()) { a.getString(it) } })

            // Later points only add.
            m.add(listOf("signalprobe-test-2"))
            assertEquals(5, svc.calls.size)
        }
    }

    @Test fun aNewMissionIsMadeInTheChosenChannel() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        FakeMissionService(certs).use { svc ->
            val (dir, c) = setup(certs, svc.port)
            assertEquals(listOf("Blue", "Red"), TakMission(dir, c, "Drive Test").accountChannels())
            assertNull(TakMission(dir, c, "Drive Test").currentChannels())
            val m = TakMission(dir, c.copy(channel = "Red Team"), "Drive Test", clientUid = "signalprobe-abc")
            m.join()
            assertTrue(svc.calls.any { it.startsWith("PUT /Marti/api/missions/Drive%20Test?") && it.substringBefore(" | ").endsWith("&group=Red%20Team") })
            assertEquals(listOf("Red Team"), m.channels)
        }
    }

    @Test fun anExistingMissionsChannelIsRead() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        FakeMissionService(certs, exists = true).use { svc ->
            val (dir, c) = setup(certs, svc.port)
            assertEquals(listOf("Blue"), TakMission(dir, c, "Drive Test").currentChannels())
            val m = TakMission(dir, c.copy(channel = "Red"), "Drive Test")
            m.join()
            assertEquals(listOf("Blue"), m.channels)   // already made: joined where it is, not moved
        }
    }

    @Test fun anExistingMissionIsJoinedNotCreated() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        FakeMissionService(certs, exists = true).use { svc ->
            val (dir, c) = setup(certs, svc.port)
            val m = TakMission(dir, c, "Drive Test")
            m.add(listOf("p1"))
            assertFalse(m.created)
            assertFalse(svc.calls.any { it.startsWith("PUT /Marti/api/missions/Drive%20Test?") })
        }
    }

    @Test fun refusalsAreExplained() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        FakeMissionService(certs, exists = true, subCode = 403).use { svc ->
            val (dir, c) = setup(certs, svc.port)
            val e = runCatching { TakMission(dir, c, "Drive Test").add(listOf("p1")) }.exceptionOrNull()
            assertTrue(e?.message ?: "", e!!.message!!.contains("password or be invite-only"))
        }
        FakeMissionService(certs, exists = true, contentsCode = 403).use { svc ->
            val (dir, c) = setup(certs, svc.port)
            val e = runCatching { TakMission(dir, c, "Drive Test").add(listOf("p1")) }.exceptionOrNull()
            assertTrue(e?.message ?: "", e!!.message!!.contains("may only read the mission"))
        }
        val (dir, c) = setup(certs, java.net.ServerSocket(0).use { it.localPort })
        val e = runCatching { TakMission(dir, c, "Drive Test").add(listOf("p1")) }.exceptionOrNull()
        assertTrue(e?.message ?: "", e!!.message!!.contains("Could not reach the server's mission service"))
    }

    @Test fun theLiveFeedStillCountsAPointSentWhenAddingFails() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        FakeMissionService(certs, exists = true, contentsCode = 403).use { svc ->
            val (dir, c) = setup(certs, svc.port)
            var t = 0L
            val sent = mutableListOf<String>()
            val s = MissionSender({ sent += it; true }, TakMission(dir, c, "Drive Test"), now = { t })
            val xml = LiveFeed.testPoint("Drive Test", 44.9, -123.0).xml()
            assertTrue(s.send(xml))
            assertTrue(s.missionError!!.contains("may only read"))
            val tries = svc.calls.size
            t += 60_000; assertTrue(s.send(xml)); assertEquals(tries, svc.calls.size)   // paused
            t += MissionSender.RETRY_MS; s.send(xml); assertTrue(svc.calls.size > tries)  // tries again
            assertEquals(3, sent.size)
        }
        FakeMissionService(certs, exists = true).use { svc ->
            val (dir, c) = setup(certs, svc.port)
            val s = MissionSender({ true }, TakMission(dir, c, "Drive Test"))
            val p = LiveFeed.testPoint("Drive Test", 44.9, -123.0)
            assertTrue(s.send(p.xml()))
            assertNull(s.missionError)
            assertTrue(svc.calls.last().contains(p.uid))
            val calls = svc.calls.size
            assertTrue(s.send(p.xml()))                       // the same uid again (a Live Marker moving)
            assertEquals(calls, svc.calls.size)               // is not added twice
        }
        // The mission is joined before the first point goes out, so the server delivers it to the mission's devices.
        FakeMissionService(certs, exists = true).use { svc ->
            val (dir, c) = setup(certs, svc.port)
            var callsAtSend = -1
            val s = MissionSender({ callsAtSend = svc.calls.size; true }, TakMission(dir, c, "Drive Test"))
            s.send(LiveFeed.testPoint("Drive Test", 44.9, -123.0).xml())
            assertTrue(svc.calls.take(callsAtSend).any { it.contains("/subscription?") })
        }
        // A point the server never got is not added.
        val s = MissionSender({ false }, null)
        assertFalse(s.send("<event uid=\"x\"/>"))
    }

    private fun tick(i: Int): String {
        val lat = 44.0 + i * 100 / 111_320.0
        val sub = """{"slot":0,"carrier":"T-Mobile","service":{"state":0,"operator":"T-Mobile"},""" +
            """"signal":{"ageMs":800,"parts":[{"rat":"LTE","rsrp":-90,"rsrq":-11,"rssnr":6}]},"display":{"networkType":13,"override":0}}"""
        return """{"time":"2026-12-03T19:00:0$i.000Z","location":{"lat":$lat,"lon":-122.5,"accuracyM":4.0,"ageMs":500},"subs":[$sub]}"""
    }

    @Test fun theWholeDriveGoesIntoTheMissionAndReplacesItsEarlierCopy() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        FakeMissionService(certs, exists = true).use { svc ->
            val (dir, c) = setup(certs, svc.port)
            val run = tmp.newFolder("20261203-190000")
            File(run, "ticks.jsonl").writeText((0..3).joinToString("\n") { tick(it) })
            DriveSync.queue(run)
            assertTrue(DriveSync.isPending(run))

            val first = DriveSync.send(run, dir, c, tmp.newFolder())
            assertFalse(first.replaced)
            assertFalse(DriveSync.isPending(run))
            assertEquals("hash1", DriveSync.sentHash(run))
            val upload = svc.calls.single { it.startsWith("POST /Marti/sync/upload?") }
            assertTrue(upload, upload.contains("name=2026-12-03_1900_Lane_SignalProbe.zip") &&
                upload.contains("&keywords=missionpackage&keywords=SignalProbe&keywords=2026-12-03&keywords=Lane&"))
            assertTrue(svc.uploads.single() > 100)
            assertTrue(svc.calls.any { it.startsWith("PUT /Marti/api/missions/Drive-Test-Coverage/contents?") && it.contains("\"hashes\":[\"hash1\"]") })

            // Sent again (say after a rename): the new copy goes in and the old one comes out.
            val again = DriveSync.send(run, dir, c, tmp.newFolder())
            assertTrue(again.replaced)
            assertEquals("hash2", DriveSync.sentHash(run))
            assertTrue(svc.calls.any { it.startsWith("DELETE /Marti/api/missions/Drive-Test-Coverage/contents?hash=hash1") })
        }
    }

    @Test fun aDriveWithoutGpsIsExplained() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        val (dir, c) = setup(certs, 1)
        val run = tmp.newFolder("20261203-190000")
        File(run, "ticks.jsonl").writeText("")
        val e = runCatching { DriveSync.send(run, dir, c, tmp.newFolder()) }.exceptionOrNull()
        assertTrue(e?.message ?: "", e!!.message!!.contains("no GPS positions"))
    }

    @Test fun thePhoneKeepsOneDeviceNameAndTheApiPortIsSaved() {
        val dir = tmp.newFolder()
        val a = TakSetup.clientUid(dir)
        assertTrue(a.startsWith("signalprobe-"))
        assertEquals(a, TakSetup.clientUid(dir))
        val c = TakConfig("h", 8089, "ssl", "d", null, null, null, null, enroll = false)
        assertEquals(8443, TakConfig.fromJson(c.toJson()).apiPort)
        assertEquals(9443, TakConfig.fromJson(c.copy(apiPort = 9443).toJson()).apiPort)
        val old = c.toJson().apply { remove("apiPort") }
        assertEquals(8443, TakConfig.fromJson(old).apiPort)
    }
}
