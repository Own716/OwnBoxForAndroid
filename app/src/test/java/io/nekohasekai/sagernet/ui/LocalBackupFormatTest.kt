package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalBackupFormatTest {
    @Test fun acceptsBothFormatsInAnyCase() {
        for (name in listOf("backup.json", "a.b.JSON", "备份.JsOn")) {
            assertEquals(LocalBackupFormat.JSON, LocalBackupFormat.fromName(name))
        }
        for (name in listOf("backup.zip", "a.b.ZIP", "备份.zIp")) {
            assertEquals(LocalBackupFormat.ZIP, LocalBackupFormat.fromName(name))
        }
    }

    @Test fun rejectsMissingOrMisleadingExtensions() {
        for (name in listOf("", "json", "zip", "notjson", "a.json.tmp", "a.zip.exe", "a.thrbackup")) {
            assertNull(LocalBackupFormat.fromName(name))
        }
    }
}
