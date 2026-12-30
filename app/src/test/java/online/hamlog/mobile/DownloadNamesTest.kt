package online.hamlog.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadNamesTest {
    @Test fun readsHeaderVariants() {
        assertEquals("log.adi", DownloadNames.choose("attachment; filename=log.adi", null))
        assertEquals("my log.adi", DownloadNames.choose("attachment; filename=\"my log.adi\"; size=12", null))
        assertEquals("журнал.adi", DownloadNames.choose("attachment; filename=\"log.adi\"; filename*=UTF-8''%D0%B6%D1%83%D1%80%D0%BD%D0%B0%D0%BB.adi", null))
        assertEquals("a;b.adi", DownloadNames.choose("attachment; filename=\"a;b.adi\"", null))
    }

    @Test fun fallsBackWhenHeaderIsMissingOrBroken() {
        assertEquals("export.adi", DownloadNames.choose(null, "export.adi"))
        assertEquals("export.adi", DownloadNames.choose("attachment", "export.adi"))
        assertEquals("log.adi", DownloadNames.choose("attachment; filename=log.adi; filename*=UTF-8''%ZZ", null))
        assertEquals("hamlog-download", DownloadNames.choose(null, null))
    }

    @Test fun neverEscapesTheDownloadFolderAndKeepsExtension() {
        val name = DownloadNames.choose("attachment; filename=\"../../etc/x.adi\"", null)
        assertFalse(name.contains('/'))
        assertFalse(name.startsWith("."))
        val long = DownloadNames.choose(null, "a".repeat(300) + ".pdf")
        assertTrue(long.length <= 120 && long.endsWith(".pdf"))
    }
}
