package dev.kyleporter.harnessremote.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SaveToPhoneTest {

    @Test fun fileExtensionIgnoresFoldersAndLowercases() {
        assertEquals("png", fileExtension("a/b/photo.PNG"))
        assertEquals("apk", fileExtension("C:\\Users\\Kyle\\Downloads\\HarnessRemote-1.6.205.APK"))
        assertEquals("gz", fileExtension("archive.tar.gz"))
        assertEquals("", fileExtension("noextension"))
        assertEquals("", fileExtension(""))
    }

    @Test fun sanitizeDownloadNameReplacesForbiddenCharacters() {
        assertEquals("bad_name__x_.apk", sanitizeDownloadName("bad:name?<x>.apk"))
        assertEquals("C__Users_Kyle_file.apk", sanitizeDownloadName("C:\\Users\\Kyle\\file.apk"))
        assertEquals("a_b_c", sanitizeDownloadName("a/b\\c"))
        assertEquals("a_b", sanitizeDownloadName("a\u0001b"))
        assertEquals("a_b", sanitizeDownloadName("a\u001fb"))
    }

    @Test fun sanitizeDownloadNameTrimsAndFallsBackToDownload() {
        assertEquals("spaced", sanitizeDownloadName("  spaced  "))
        assertEquals("download", sanitizeDownloadName(""))
        assertEquals("download", sanitizeDownloadName("   "))
        assertEquals("download", sanitizeDownloadName("\u0000\u0001"))
    }

    @Test fun uniquifyNameInsertsCounterBeforeTheExtension() {
        assertEquals("HarnessRemote-1.6.205 (1).apk", uniquifyName("HarnessRemote-1.6.205.apk", 1))
        assertEquals("HarnessRemote-1.6.205 (2).apk", uniquifyName("HarnessRemote-1.6.205.apk", 2))
        assertEquals("a.b (3).apk", uniquifyName("a.b.apk", 3))
        assertEquals("noext (1)", uniquifyName("noext", 1))
    }
}
