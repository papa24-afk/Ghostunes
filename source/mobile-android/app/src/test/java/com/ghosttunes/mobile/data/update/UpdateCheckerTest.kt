package com.ghosttunes.mobile.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateCheckerTest {
    private val file = """{"versionCode": 46, "versionName": "3.1.0", "apk": "android/Ghosttunes-3.1.0.apk", "notes": "Faster air transfer", "extra": 1}"""

    @Test fun `a newer version is reported with its download link`() {
        val r = UpdateChecker.parse(file)!!
        val u = UpdateChecker.evaluate(r, current = 45, branch = "main")!!
        assertEquals("3.1.0", u.versionName)
        assertEquals("Faster air transfer", u.notes)
        assertEquals("https://github.com/${UpdateChecker.REPO}/raw/main/android/Ghosttunes-3.1.0.apk", u.downloadUrl)
    }

    @Test fun `same or older version, or a broken file, says nothing`() {
        val r = UpdateChecker.parse(file)!!
        assertNull(UpdateChecker.evaluate(r, current = 46, branch = "main"))
        assertNull(UpdateChecker.evaluate(r, current = 50, branch = "main"))
        assertNull(UpdateChecker.parse("not json"))
        assertNull(UpdateChecker.evaluate(UpdateChecker.Release(99, "9", apk = ""), 45, "main"))
    }

    @Test fun `spaces in the file name are made safe for the link`() {
        val u = UpdateChecker.evaluate(UpdateChecker.Release(99, "9.0", "android/Ghosttunes 9.apk"), 1, "master")!!
        assertEquals("https://github.com/${UpdateChecker.REPO}/raw/master/android/Ghosttunes%209.apk", u.downloadUrl)
    }
}
