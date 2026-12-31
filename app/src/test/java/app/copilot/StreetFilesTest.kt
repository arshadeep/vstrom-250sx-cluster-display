package app.copilot

import app.copilot.core.*
import java.io.File
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StreetFilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val day = 86_400_000L
    private var clock = 1_800_000_000_000L
    private val files by lazy { StreetFiles(tmp.root) { clock } }
    private fun at(i: Int) = LatLng(12.0 + i * 0.05, 77.0)
    private fun ways(i: Int) = JSONArray().put(i)
    private fun count() = tmp.root.listFiles()!!.size

    @Test fun dailyRoadsOutliveALongRideOnNewOnes() {
        files.save(at(0), ways(0)); clock += 60_000
        files.save(at(1), ways(1))
        for (i in 2 until 2 + StreetFiles.KEEP + 20) {
            clock += 60_000
            if (i % 10 == 0) assertEquals(0, files.near(at(0), 700.0)!!.second.getInt(0))
            files.save(at(i), ways(i))
        }
        assertEquals(StreetFiles.KEEP, count())
        assertNotNull(files.near(at(0), 700.0))
        assertNull("not ridden again, so it goes", files.near(at(1), 700.0))
    }

    @Test fun usedStreetsAreStillFetchedAgainAfterSixtyDays() {
        files.save(at(0), ways(0))
        repeat(59) { clock += day; assertNotNull(files.near(at(0), 700.0)) }
        clock += day
        assertNull(files.near(at(0), 700.0))
        files.save(at(0), ways(7))
        assertEquals(7, files.near(at(0), 700.0)!!.second.getInt(0))
    }

    @Test fun filesFromTheOldVersionKeepTheirFetchDate() {
        File(tmp.root, "12.00000_77.00000.json").apply { writeText("[5]"); setLastModified(clock - 50 * day) }
        assertEquals(5, files.near(at(0), 700.0)!!.second.getInt(0))
        assertEquals(1, count())
        clock += 9 * day; assertNotNull(files.near(at(0), 700.0))
        clock += day; assertNull(files.near(at(0), 700.0))
    }

    @Test fun damagedAndFarPatchesAreNotUsed() {
        File(tmp.root, "12.00000_77.00000.json").apply { writeText("[5"); setLastModified(clock) }
        assertNull(files.near(at(0), 700.0)); assertEquals(0, count())
        files.save(at(1), ways(1)); assertNull(files.near(at(0), 700.0))
    }
}
