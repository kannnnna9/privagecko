package id.privagecko.browser.adblock

import java.io.File
import java.io.IOException
import java.util.zip.GZIPInputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FilterStoreTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun savesAndLoadsCompressedFiltersAndMetadataAtomically() {
        val baseDir = File(tempFolder.root, "adblock")
        val store = FilterStore(baseDir)
        val rules = ParsedFilterRules(
            blockedDomains = setOf("b.id", "a.com"),
            allowedDomains = setOf("ok.com")
        )
        val metadata = FilterMetadata(
            domainCount = 2,
            allowCount = 1,
            updatedAtIso = "2026-12-13T02:00:00Z",
            sourceLabel = "Online (AdGuard + ABPindo)"
        )

        store.saveAtomically(rules, metadata)

        val fileNames = baseDir.listFiles()?.map { it.name }?.toSet()
        assertEquals(setOf("domains.txt.gz", "allowlist.txt", "metadata.json"), fileNames)

        val gzFile = File(baseDir, "domains.txt.gz")
        val gzBytes = gzFile.readBytes()
        assertTrue(gzBytes.size >= 2)
        assertEquals(0x1f.toByte(), gzBytes[0])
        assertEquals(0x8b.toByte(), gzBytes[1])
        val decompressedLines = GZIPInputStream(gzFile.inputStream()).bufferedReader(Charsets.UTF_8).use {
            it.readLines()
        }
        assertEquals(listOf("a.com", "b.id"), decompressedLines)

        val allowLines = File(baseDir, "allowlist.txt").readLines(Charsets.UTF_8)
        assertEquals(listOf("ok.com"), allowLines)

        val rawMeta = JSONObject(File(baseDir, "metadata.json").readText(Charsets.UTF_8))
        assertEquals(2, rawMeta.getInt("domainCount"))
        assertEquals(1, rawMeta.getInt("allowCount"))
        assertEquals("2026-12-13T02:00:00Z", rawMeta.getString("updatedAtIso"))
        assertEquals("Online (AdGuard + ABPindo)", rawMeta.getString("sourceLabel"))

        val loaded = store.loadOverride()
        assertEquals(
            StoredFilters(
                blockedDomains = listOf("a.com", "b.id"),
                allowedDomains = listOf("ok.com"),
                metadata = metadata
            ),
            loaded
        )

        val fallback = FilterMetadata(0, 0, "1970-01-01T00:00:00Z", "Bawaan")
        assertEquals(metadata, store.readMetadata(fallback))
    }

    @Test
    fun returnsNullWhenNoOverrideExists() {
        val emptyDir = tempFolder.newFolder("empty_adblock")
        val emptyStore = FilterStore(emptyDir)
        val fallback = FilterMetadata(
            domainCount = 203290,
            allowCount = 11,
            updatedAtIso = "2026-12-13T10:53:44Z",
            sourceLabel = "Bawaan (AdGuard DNS + ABPindo)"
        )

        assertNull(emptyStore.loadOverride())
        assertEquals(fallback, emptyStore.readMetadata(fallback))

        val missingDirStore = FilterStore(File(tempFolder.root, "does_not_exist"))
        assertNull(missingDirStore.loadOverride())
        assertEquals(fallback, missingDirStore.readMetadata(fallback))
    }

    @Test
    fun overwritesExistingOverrideCleanlyAndHandlesEmptyAllowlist() {
        val baseDir = tempFolder.newFolder("overwrite_adblock")
        val store = FilterStore(baseDir)
        val initialMeta = FilterMetadata(2, 1, "2026-12-13T01:00:00Z", "Online (AdGuard + ABPindo)")
        store.saveAtomically(
            ParsedFilterRules(setOf("old1.com", "old2.com"), setOf("allow.old.com")),
            initialMeta
        )

        val updatedMeta = FilterMetadata(3, 0, "2026-12-13T03:00:00Z", "Online (AdGuard + ABPindo)")
        store.saveAtomically(
            ParsedFilterRules(setOf("z.id", "a.id", "m.id"), emptySet()),
            updatedMeta
        )

        val fileNames = baseDir.listFiles()?.map { it.name }?.toSet()
        assertEquals(setOf("domains.txt.gz", "allowlist.txt", "metadata.json"), fileNames)

        val loaded = store.loadOverride()
        assertEquals(
            StoredFilters(
                blockedDomains = listOf("a.id", "m.id", "z.id"),
                allowedDomains = emptyList(),
                metadata = updatedMeta
            ),
            loaded
        )
    }

    @Test
    fun handlesCorruptedOrIncompleteFilesGracefully() {
        val baseDir = tempFolder.newFolder("corrupt_adblock")
        val store = FilterStore(baseDir)
        val fallback = FilterMetadata(100, 5, "2026-12-13T00:00:00Z", "Bawaan")
        val validMeta = FilterMetadata(2, 1, "2026-12-13T02:00:00Z", "Online (AdGuard + ABPindo)")

        store.saveAtomically(
            ParsedFilterRules(setOf("a.com", "b.com"), setOf("ok.com")),
            validMeta
        )

        // Corrupt metadata JSON
        File(baseDir, "metadata.json").writeText("{not-valid-json", Charsets.UTF_8)
        assertEquals(fallback, store.readMetadata(fallback))
        assertNull(store.loadOverride())

        // Metadata with wrong field types or negative counts
        File(baseDir, "metadata.json").writeText(
            """{"domainCount":"two","allowCount":1,"updatedAtIso":"2026-12-13T02:00:00Z","sourceLabel":"x"}""",
            Charsets.UTF_8
        )
        assertEquals(fallback, store.readMetadata(fallback))
        assertNull(store.loadOverride())

        File(baseDir, "metadata.json").writeText(
            """{"domainCount":-5,"allowCount":1,"updatedAtIso":"2026-12-13T02:00:00Z","sourceLabel":"x"}""",
            Charsets.UTF_8
        )
        assertEquals(fallback, store.readMetadata(fallback))
        assertNull(store.loadOverride())

        // Restore valid metadata, then corrupt domains.txt.gz
        File(baseDir, "metadata.json").writeText(validMeta.toJson().toString(), Charsets.UTF_8)
        File(baseDir, "domains.txt.gz").writeText("plain text not gzip", Charsets.UTF_8)
        assertEquals(validMeta, store.readMetadata(fallback))
        assertNull(store.loadOverride())

        // Restore valid override, then delete allowlist.txt
        store.saveAtomically(
            ParsedFilterRules(setOf("a.com", "b.com"), setOf("ok.com")),
            validMeta
        )
        File(baseDir, "allowlist.txt").delete()
        assertNull(store.loadOverride())
    }

    @Test
    fun metadataSerializesAndRejectsMalformedJson() {
        val raw = """
            {
              "domainCount": 203290,
              "allowCount": 11,
              "updatedAtIso": "2026-12-13T10:53:44Z",
              "sourceLabel": "Bawaan (AdGuard DNS + ABPindo)"
            }
        """.trimIndent()

        val parsed = FilterMetadata.fromJson(raw)
        assertEquals(
            FilterMetadata(
                domainCount = 203290,
                allowCount = 11,
                updatedAtIso = "2026-12-13T10:53:44Z",
                sourceLabel = "Bawaan (AdGuard DNS + ABPindo)"
            ),
            parsed
        )
        assertEquals(parsed, FilterMetadata.fromJson(parsed!!.toJson()))

        assertNull(FilterMetadata.fromJson("{}"))
        assertNull(FilterMetadata.fromJson("""{"domainCount":10,"allowCount":0,"updatedAtIso":"","sourceLabel":"x"}"""))
        assertNull(FilterMetadata.fromJson("""{"domainCount":10,"allowCount":0,"updatedAtIso":123,"sourceLabel":"x"}"""))
        assertNull(FilterMetadata.fromJson("""{"domainCount":10.5,"allowCount":0,"updatedAtIso":"2026-12-13T00:00:00Z","sourceLabel":"x"}"""))
        assertNull(FilterMetadata.fromJson("""{"domainCount":10,"allowCount":0,"updatedAtIso":"2026-12-13T00:00:00Z","sourceLabel":null}"""))
    }

    @Test
    fun preservesExistingFilesWhenSaveTargetIsUnwritable() {
        val fileAsDir = tempFolder.newFile("not_a_directory")
        val invalidStore = FilterStore(fileAsDir)
        var threwForFileTarget = false
        try {
            invalidStore.saveAtomically(
                ParsedFilterRules(setOf("a.com"), emptySet()),
                FilterMetadata(1, 0, "2026-12-13T00:00:00Z", "Online (AdGuard + ABPindo)")
            )
        } catch (_: IOException) {
            threwForFileTarget = true
        }
        assertTrue(threwForFileTarget)

        val baseDir = tempFolder.newFolder("readonly_adblock")
        val store = FilterStore(baseDir)
        val initialMeta = FilterMetadata(1, 0, "2026-12-13T01:00:00Z", "Online (AdGuard + ABPindo)")
        store.saveAtomically(ParsedFilterRules(setOf("keep.example"), emptySet()), initialMeta)

        if (baseDir.setWritable(false)) {
            try {
                var threwForReadOnly = false
                try {
                    store.saveAtomically(
                        ParsedFilterRules(setOf("new.example"), emptySet()),
                        FilterMetadata(1, 0, "2026-12-13T02:00:00Z", "Online (AdGuard + ABPindo)")
                    )
                } catch (_: IOException) {
                    threwForReadOnly = true
                }
                assertTrue(threwForReadOnly)
            } finally {
                baseDir.setWritable(true)
            }
        }

        assertEquals(setOf("domains.txt.gz", "allowlist.txt", "metadata.json"), baseDir.listFiles()?.map { it.name }?.toSet())
        assertEquals(
            StoredFilters(
                blockedDomains = listOf("keep.example"),
                allowedDomains = emptyList(),
                metadata = initialMeta
            ),
            store.loadOverride()
        )
    }
}
