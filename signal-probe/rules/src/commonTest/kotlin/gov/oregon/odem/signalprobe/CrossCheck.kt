package gov.oregon.odem.signalprobe

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The checkpoint for the shared rules (docs/adr/0005): the app (JVM) and the Drive Test Viewer
 * (JavaScript) must turn the same recording into exactly the same map points. These tests run on
 * both; the sample (its map points, KML and TAK manifest) must give [SampleDrive.EXPECTED] word for word on each.
 *
 * With RUN_DIR (a drive folder) and RULES_OUT set, each platform also writes its result for a real
 * drive to RULES_OUT/jvm.json and RULES_OUT/js.json, which must be identical:
 *   RUN_DIR=/path/20261203-145018 RULES_OUT=/some/dir ./gradlew :rules:allTests
 */
class CrossCheck {
    @Test fun sampleDriveGivesTheSameMapPointsEverywhere() {
        val c = MapPoints.collect(SampleDrive.TICKS.lineSequence(), "Sample drive", MapPoints.homePlmns(SampleDrive.DEVICE))
        val text = dump(c)
        TestFiles.env("RULES_OUT")?.let { TestFiles.write("$it/sample-${TestFiles.platform}.json", text) }
        assertEquals(SampleDrive.EXPECTED, text)
    }

    @Test fun writeRealDrive() {
        val run = TestFiles.env("RUN_DIR") ?: return
        val out = TestFiles.env("RULES_OUT") ?: return
        val ticks = TestFiles.read("$run/ticks.jsonl") ?: return
        val name = TestFiles.read("$run/meta.json")?.let { MapPoints.parse(it) }.str("name") ?: "Drive"
        val c = MapPoints.collect(ticks.lineSequence(), name, MapPoints.homePlmns(TestFiles.read("$run/device.json")))
        TestFiles.write("$out/${TestFiles.platform}.json", dump(c))
    }

    /** Every layer as GeoJSON, one feature per line. */
    private fun dump(c: MapPoints.Collected): String = buildString {
        append("skippedNoGps ${c.skippedNoGps}\n")
        for (l in c.layers) {
            append("# ${l.title} (${l.points.size} points)\n")
            l.points.forEach { append(it.feature.toString()).append('\n') }
            append(DriveExports.kml(l))
        }
        append(DriveExports.manifest(DriveNames.packageUid("20261204-180000"), "Sample drive", c.layers.map { it.title to it.title }))
    }
}
