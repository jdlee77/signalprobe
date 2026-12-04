package gov.oregon.odem.signalprobe

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Not a check: re-exports a recorded drive with the current export rules, e.g. after a fix.
 * Runs only with RUN_DIR (a drive folder holding ticks.jsonl and device.json) and EXPORT_OUT set:
 *   RUN_DIR=/path/20261203-145018 EXPORT_OUT=/some/dir ./gradlew testDebugUnitTest --tests '*ReExport*'
 */
class ReExport {
    @Test fun write() {
        val run = System.getenv("RUN_DIR") ?: ""
        val out = System.getenv("EXPORT_OUT") ?: ""
        assumeTrue(run.isNotEmpty() && out.isNotEmpty())
        GeoJsonExport.export(File(run), File(out))
        KmzExport.export(File(run), File(out))
        TakPackageExport.export(File(run), File(out))
    }
}
