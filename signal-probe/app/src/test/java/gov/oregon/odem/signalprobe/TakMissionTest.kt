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
    private class FakeMissionService(certs: TakTestCerts, var exists: Boolean = false, val contentsCode: Int = 200, val subCode: Int = 201,
                                     /** The owner key a create returns; null: the server gives it only at subscribe. */
                                     val createToken: String? = "owner-tok",
                                     /** The key a subscribe returns: "owner-tok" for a phone a TAK admin made an owner. */
                                     val subToken: String = "tok123") : AutoCloseable {
        /** Points (uids) and files (hashes) in the mission. */
        val uids = CopyOnWriteArrayList<String>()
        val files = CopyOnWriteArrayList<String>()
        var groups = listOf("Blue")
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
            val query = target.substringAfter("?", "").split("&").filter { it.contains("=") }
                .associate { java.net.URLDecoder.decode(it.substringBefore("="), "UTF-8") to java.net.URLDecoder.decode(it.substringAfter("="), "UTF-8") }
            val owner = headers["authorization"] == "Bearer owner-tok"
            fun mission() = JSONObject().put("data", org.json.JSONArray().put(JSONObject().put("name", "Drive Test")
                .put("groups", org.json.JSONArray(groups))
                .put("contents", org.json.JSONArray(files.map { h -> JSONObject().put("timestamp", "2026-12-15T10:00:00Z")
                    .put("data", JSONObject().put("name", "$h.zip").put("hash", h).put("size", 21581).put("keywords", org.json.JSONArray(listOf("SignalProbe")))) }))
                .put("uids", org.json.JSONArray(uids.map { u -> JSONObject().put("data", u).put("timestamp", "2026-12-15T09:00:00Z") })))).toString()
            var zip: ByteArray? = null
            val (code, answer) = when {
                path == "/Marti/sync/upload" -> { uploads += body.length; 200 to """{"Hash":"hash${uploads.size}","Name":"x"}""" }
                path == "/Marti/api/groups/all" -> 200 to """{"data":[{"name":"Red","direction":"IN"},{"name":"Red","direction":"OUT"},{"name":"Blue","direction":"OUT"}]}"""
                !path.startsWith("/Marti/api/missions/") -> 404 to ""
                !exists && method != "PUT" -> 404 to ""
                path.endsWith("/contents") && method == "DELETE" -> {
                    query["uid"]?.let { uids.remove(it) }; query["hash"]?.let { files.remove(it) }; 200 to "{}"
                }
                path.endsWith("/contents") -> {
                    if (contentsCode == 200) {
                        val o = JSONObject(body)
                        o.optJSONArray("uids")?.let { a -> for (i in 0 until a.length()) if (a.getString(i) !in uids) uids += a.getString(i) }
                        o.optJSONArray("hashes")?.let { a -> for (i in 0 until a.length()) files += a.getString(i) }
                    }
                    contentsCode to "{}"
                }
                path.endsWith("/subscription") -> subCode to """{"data":{"token":"$subToken"}}"""
                path.endsWith("/role") -> 200 to """{"data":{"type":"${if (owner) "MISSION_OWNER" else "MISSION_SUBSCRIBER"}"}}"""
                path.endsWith("/archive") -> { zip = byteArrayOf(0x50, 0x4b, 3, 4, 1, 2, 3); 200 to "" }
                method == "GET" -> 200 to mission()
                method == "DELETE" -> if (owner) { exists = false; uids.clear(); files.clear(); 200 to "{}" } else 403 to ""
                else -> {   // PUT on the mission: create it
                    exists = true
                    query["group"]?.let { groups = listOf(it) }
                    201 to JSONObject(mission()).apply { createToken?.let { put("token", it) } }.toString()
                }
            }
            val bytes = zip ?: answer.toByteArray()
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

    @Test fun aDriverPhoneNeverCreatesTheMission() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        FakeMissionService(certs).use { svc ->
            val (dir, c) = setup(certs, svc.port)
            val e = runCatching { TakMission(dir, c, "Drive Test").add(listOf("signalprobe-test-1")) }.exceptionOrNull()
            assertTrue(e?.message ?: "", e!!.message!!.contains("Ask your drive test lead to set it up"))
            assertFalse(svc.calls.any { it.startsWith("PUT ") })
        }
    }

    @Test fun theLeadCreatesTheMissionAndKeepsTheOwnerKey() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        FakeMissionService(certs).use { svc ->
            val (dir, c) = setup(certs, svc.port)
            assertEquals(listOf("Blue", "Red"), TakMission(dir, c, "Drive Test").accountChannels())
            assertNull(TakMission(dir, c, "Drive Test").currentChannels())
            val m = TakMission(dir, c.copy(channel = "Red Team"), "Drive Test", clientUid = "signalprobe-abc")
            assertFalse(m.isOwner)
            m.create()
            assertTrue(m.created)
            assertEquals(listOf("Red Team"), m.channels)
            val create = svc.calls.single { it.startsWith("PUT /Marti/api/missions/Drive%20Test?") }.substringBefore(" | ")
            assertEquals("PUT /Marti/api/missions/Drive%20Test?creatorUid=signalprobe-abc&tool=public&defaultRole=MISSION_SUBSCRIBER&description=" +
                java.net.URLEncoder.encode(TakMission.DESCRIPTION, "UTF-8").replace("+", "%20") + "&group=Red%20Team", create)

            // The key is kept, so this phone stays the owner: it uses the key and does not join again as a member.
            val again = TakMission(dir, c, "Drive Test", clientUid = "signalprobe-abc")
            assertTrue(again.isOwner)
            again.add(listOf("signalprobe-test-1"))
            assertEquals("Bearer owner-tok", svc.calls.last().split(" | ")[1])
            assertFalse(svc.calls.any { it.contains("/subscription?") })
            assertEquals("MISSION_OWNER", again.role())

            // Another phone joins as a member and has no key.
            val other = TakMission(setup(certs, svc.port).first, c, "Drive Test")
            assertFalse(other.isOwner)
            assertEquals("MISSION_SUBSCRIBER", other.role())

            // A name already taken is not made again.
            val e = runCatching { TakMission(dir, c, "Drive Test").create() }.exceptionOrNull()
            assertTrue(e?.message ?: "", e!!.message!!.contains("already has a folder named Drive Test"))
        }
    }

    @Test fun aServerThatGivesTheKeyOnlyAtSubscribeStillMakesThisPhoneTheOwner() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        FakeMissionService(certs, createToken = null).use { svc ->
            val (dir, c) = setup(certs, svc.port)
            TakMission(dir, c, "Drive Test").create()
            assertEquals("tok123", MissionKeys.get(dir, c.host, "Drive Test"))
        }
    }

    @Test fun theOwnerSeesWhatIsInsideBacksItUpCleansUpAndDeletesIt() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        FakeMissionService(certs).use { svc ->
            val (dir, c) = setup(certs, svc.port)
            val m = TakMission(dir, c, "Drive Test")
            m.create()
            svc.files += "hashA"
            svc.uids += listOf("signalprobe-aaaa1111-sim1-l1", "signalprobe-aaaa1111-sim1", "signalprobe-test-1234", "ANDROID-someone-else")
            val info = m.info()
            assertEquals(listOf("hashA.zip"), info.files.map { it.name })
            assertEquals(21581L, info.files[0].sizeBytes)
            assertEquals(4, info.items.size)
            assertEquals(listOf("signalprobe-aaaa1111-sim1-l1", "signalprobe-aaaa1111-sim1"), info.liveItems.map { it.uid })
            assertEquals(0, info.percentFull)

            assertEquals(2, m.removeItems(info.liveItems.map { it.uid }))
            assertEquals(listOf("signalprobe-test-1234", "ANDROID-someone-else"), svc.uids.toList())

            assertEquals(listOf<Byte>(0x50, 0x4b, 3, 4, 1, 2, 3), m.archive().toList())

            // A member's phone can't delete it, even on a server that would let it.
            val member = TakMission(setup(certs, svc.port).first, c, "Drive Test")
            val e = runCatching { member.delete() }.exceptionOrNull()
            assertTrue(e?.message ?: "", e!!.message!!.contains("Only the phone that owns"))
            assertTrue(svc.exists)

            m.delete()
            assertFalse(svc.exists)
            assertTrue(svc.calls.any { it.startsWith("DELETE /Marti/api/missions/Drive%20Test?") && it.contains("deepDelete=false") })
            assertNull(MissionKeys.get(dir, c.host, "Drive Test"))
        }
    }

    @Test fun aPhoneATakAdminMadeAnOwnerKeepsItsKey() {
        val certs = TakTestCerts(tmp.newFolder("certs"))
        FakeMissionService(certs, exists = true).use { svc ->
            val (dir, c) = setup(certs, svc.port)
            assertFalse(TakMission(dir, c, "Drive Test").adoptOwnerRole())
            assertNull(MissionKeys.get(dir, c.host, "Drive Test"))
        }
        FakeMissionService(certs, exists = true, subToken = "owner-tok").use { svc ->
            val (dir, c) = setup(certs, svc.port)
            assertTrue(TakMission(dir, c, "Drive Test").adoptOwnerRole())
            assertTrue(TakMission(dir, c, "Drive Test").isOwner)
        }
    }

    @Test fun cleanupWarningsAndBackupNames() {
        val now = java.time.Instant.parse("2026-12-15T18:00:00Z").toEpochMilli()
        val info = MissionInfo("", emptyList(), emptyList(), listOf(
            MissionInfo.Item("signalprobe-aaaa1111-sim1-l1", "2026-12-01T10:00:00Z"),
            MissionInfo.Item("signalprobe-aaaa1111-sim1", "2026-12-14T10:00:00Z"),
            MissionInfo.Item("signalprobe-bbbb2222-gap-1", null),
            MissionInfo.Item("signalprobe-test-0001", "2026-12-01T10:00:00Z"),
            MissionInfo.Item("ANDROID-abc", "2026-12-01T10:00:00Z")))
        assertEquals(listOf("signalprobe-aaaa1111-sim1-l1", "signalprobe-bbbb2222-gap-1"),
            info.liveItemsOlderThan(now, 7 * 24 * 3_600_000L).map { it.uid })
        assertNull(MissionInfo.fullWarning(74))
        assertTrue(MissionInfo.fullWarning(75)!!.startsWith("The folder is 75% full. Clean up"))
        assertTrue(MissionInfo.fullWarning(93)!!.contains("stop adding to it"))
        assertEquals("2026-12-15_Drive-Test-Coverage_backup.zip",
            MissionInfo.backupName("Drive-Test-Coverage", now, java.time.ZoneId.of("America/Los_Angeles")))
        // Late evening in Oregon is already the next day in UTC: the phone's own date is used.
        assertEquals("2026-12-15_Drive-Test_backup.zip",
            MissionInfo.backupName("Drive Test", java.time.Instant.parse("2026-12-16T06:30:00Z").toEpochMilli(), java.time.ZoneId.of("America/Los_Angeles")))
    }

    @Test fun fullnessCountsTheFullerLimit() {
        fun info(points: Int, files: Int) = MissionInfo("", emptyList(),
            List(files) { MissionInfo.DriveFile("f", "h$it", 1, null, emptyList()) }, List(points) { MissionInfo.Item("u$it", null) })
        assertEquals(50, info(4096, 0).percentFull)
        assertEquals(75, info(100, 3072).percentFull)
        assertEquals(0, MissionInfo.parse("not json").percentFull)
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

            // The Drive's Live Feed items are taken out once the whole Drive is in; other items stay.
            DriveSync.saveLiveDriveId(run, "abcd1234", "Drive Test")
            svc.uids += listOf("signalprobe-abcd1234-sim1-l1", "signalprobe-abcd1234-sim1", "signalprobe-ffff0000-sim1")
            val first = DriveSync.send(run, dir, c, tmp.newFolder())
            assertFalse(first.replaced)
            assertEquals(2, first.liveRemoved)
            assertEquals(listOf("signalprobe-ffff0000-sim1"), svc.uids.toList())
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

            // "Remove from TAK folder" takes it out and forgets it was sent.
            DriveSync.remove(run, dir, c)
            assertTrue(svc.calls.any { it.startsWith("DELETE /Marti/api/missions/Drive-Test-Coverage/contents?hash=hash2") })
            assertNull(DriveSync.sentHash(run))
            assertEquals(emptyList<String>(), svc.files.toList())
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
