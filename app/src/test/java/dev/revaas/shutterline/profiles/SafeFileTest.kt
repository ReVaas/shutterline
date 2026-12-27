package dev.revaas.shutterline.profiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SafeFileTest {
    @get:Rule val folder = TemporaryFolder()
    private val file get() = File(folder.root, "profiles.json")
    private fun fail(): Nothing = throw IllegalArgumentException("not valid")

    @Test fun savesAndReplaces() {
        val safe = SafeFile(file)
        assertNull(safe.read { it })
        safe.write("one")
        safe.write("two")
        assertEquals("two", safe.read { it })
        assertFalse(safe.hasDamagedCopy)
        assertEquals(listOf("profiles.json"), folder.root.list()!!.toList())
    }

    @Test fun savingAfterAFailedReadKeepsTheOldContents() {
        file.writeText("old profiles")
        val safe = SafeFile(file)
        assertNull(safe.read<String> { fail() })
        assertTrue(safe.hasDamagedCopy)
        safe.write("new")
        assertEquals("new", safe.read { it })
        assertEquals("old profiles", File(folder.root, "profiles.json.damaged-1").readText())
    }

    @Test fun keepsEveryDamagedCopy() {
        for (text in listOf("first", "second")) {
            file.writeText(text)
            SafeFile(file).read<String> { fail() }
        }
        assertEquals("first", File(folder.root, "profiles.json.damaged-1").readText())
        assertEquals("second", File(folder.root, "profiles.json.damaged-2").readText())
    }

    @Test fun aLeftoverPartialSaveIsIgnored() {
        SafeFile(file).write("good")
        File(folder.root, "profiles.json.new").writeText("go")
        assertEquals("good", SafeFile(file).read { it })
    }
}
