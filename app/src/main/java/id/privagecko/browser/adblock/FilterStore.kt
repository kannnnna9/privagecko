package id.privagecko.browser.adblock

import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

data class StoredFilters(
    val blockedDomains: List<String>,
    val allowedDomains: List<String>,
    val metadata: FilterMetadata
)

class FilterStore(private val baseDir: File) {

    private val ioLock = Any()

    fun saveAtomically(rules: ParsedFilterRules, metadata: FilterMetadata) {
        synchronized(ioLock) {
            if (!baseDir.exists() && !baseDir.mkdirs()) {
                throw IOException("Gagal membuat direktori penyimpanan filter: ${baseDir.absolutePath}")
            }
            if (!baseDir.isDirectory) {
                throw IOException("Path penyimpanan filter bukan direktori: ${baseDir.absolutePath}")
            }

            val sortedBlocked = rules.blockedDomains
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .sorted()
                .toList()
            val sortedAllowed = rules.allowedDomains
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .sorted()
                .toList()

            var domainsTmp: File? = null
            var allowlistTmp: File? = null
            var metadataTmp: File? = null

            try {
                domainsTmp = File.createTempFile("domains.", ".txt.gz.tmp", baseDir)
                allowlistTmp = File.createTempFile("allowlist.", ".txt.tmp", baseDir)
                metadataTmp = File.createTempFile("metadata.", ".json.tmp", baseDir)

                writeGzipLines(domainsTmp, sortedBlocked)
                writePlainLines(allowlistTmp, sortedAllowed)
                metadataTmp.writeText(metadata.toJson().toString(2) + "\n", Charsets.UTF_8)

                moveAtomically(domainsTmp, File(baseDir, DOMAINS_FILE))
                moveAtomically(allowlistTmp, File(baseDir, ALLOWLIST_FILE))
                moveAtomically(metadataTmp, File(baseDir, METADATA_FILE))
            } finally {
                domainsTmp?.delete()
                allowlistTmp?.delete()
                metadataTmp?.delete()
            }
        }
    }

    fun loadOverride(): StoredFilters? {
        synchronized(ioLock) {
            val domainsFile = File(baseDir, DOMAINS_FILE)
            val allowlistFile = File(baseDir, ALLOWLIST_FILE)
            val metadataFile = File(baseDir, METADATA_FILE)
            if (!domainsFile.isFile || !allowlistFile.isFile || !metadataFile.isFile) {
                return null
            }

            return try {
                val metadata = FilterMetadata.fromJson(metadataFile.readText(Charsets.UTF_8))
                    ?: return null
                val blockedDomains = GZIPInputStream(domainsFile.inputStream().buffered())
                    .bufferedReader(Charsets.UTF_8)
                    .use { reader -> readNonEmptyLines(reader) }
                val allowedDomains = allowlistFile
                    .bufferedReader(Charsets.UTF_8)
                    .use { reader -> readNonEmptyLines(reader) }
                StoredFilters(
                    blockedDomains = blockedDomains,
                    allowedDomains = allowedDomains,
                    metadata = metadata
                )
            } catch (_: Exception) {
                null
            }
        }
    }

    fun readMetadata(fallback: FilterMetadata): FilterMetadata {
        synchronized(ioLock) {
            val metadataFile = File(baseDir, METADATA_FILE)
            if (!metadataFile.isFile) {
                return fallback
            }
            return try {
                FilterMetadata.fromJson(metadataFile.readText(Charsets.UTF_8)) ?: fallback
            } catch (_: Exception) {
                fallback
            }
        }
    }

    private fun writeGzipLines(target: File, lines: List<String>) {
        GZIPOutputStream(target.outputStream().buffered()).bufferedWriter(Charsets.UTF_8).use { writer ->
            for (line in lines) {
                writer.write(line)
                writer.write("\n")
            }
        }
    }

    private fun writePlainLines(target: File, lines: List<String>) {
        target.bufferedWriter(Charsets.UTF_8).use { writer ->
            for (line in lines) {
                writer.write(line)
                writer.write("\n")
            }
        }
    }

    private fun readNonEmptyLines(reader: BufferedReader): List<String> {
        val result = ArrayList<String>()
        while (true) {
            val line = reader.readLine() ?: break
            val trimmed = line.trim()
            if (trimmed.isNotEmpty()) {
                result.add(trimmed)
            }
        }
        return result
    }

    private fun moveAtomically(source: File, destination: File) {
        try {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    companion object {
        const val DOMAINS_FILE = "domains.txt.gz"
        const val ALLOWLIST_FILE = "allowlist.txt"
        const val METADATA_FILE = "metadata.json"
    }
}
