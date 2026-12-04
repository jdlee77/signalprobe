package gov.oregon.odem.signalprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RunMetaTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun savesAndLoadsAName() {
        val run = tmp.newFolder("20261203-190000")
        RunMeta("Hwy 20 Sweet Home to Sisters", 2520).save(run)
        assertEquals(RunMeta("Hwy 20 Sweet Home to Sisters", 2520), RunMeta.load(run))
        assertEquals("Hwy 20 Sweet Home to Sisters", RunMeta.displayName(run))
    }

    @Test fun unnamedRecordingsAreNamedByStartTime() {
        val run = tmp.newFolder("20261203-190000")
        assertNull(RunMeta.load(run).name)
        assertEquals("Drive Thu Dec 3, 7:00 PM", RunMeta.displayName(run))
    }

    @Test fun durationFallsBackToCountingSeconds() {
        val run = tmp.newFolder("20261203-190000")
        java.io.File(run, "ticks.jsonl").writeText("{}\n{}\n{}\n")
        assertEquals(3, RunMeta.durationSec(run))
    }

    @Test fun safeNamesHaveNoPunctuation() {
        assertEquals("Hwy-20-Sweet-Home-Sisters", RunMeta.safe("Hwy 20: Sweet Home / Sisters!"))
    }
}
