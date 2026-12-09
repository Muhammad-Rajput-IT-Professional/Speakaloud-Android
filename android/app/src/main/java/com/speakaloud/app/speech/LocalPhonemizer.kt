package com.speakaloud.app.speech

import android.content.res.AssetManager
import com.github.csukuangfj.piper.phonemize.piperPhonemizeInitialize
import com.github.csukuangfj.piper.phonemize.piperPhonemizeText
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Genuine eSpeak-NG frontend supplied by the official piper-phonemize 1.6.1 AAR (GPL-3.0-or-later).
 * sherpa 2.x does not phonemize text or read espeak-ng-data itself.
 */
internal class LocalPhonemizer(private val assets: AssetManager) {
    fun prepare(root: File, session: SpeechSession, status: (String) -> Unit): File = synchronized(lock) {
        session.check()
        val target = File(root, "phonemizer-1.6.1")
        if (valid(target, session)) return@synchronized target
        val staging = File(root, "phonemizer-1.6.1.staging")
        try {
            check(!staging.exists() || staging.deleteRecursively()) { "Cannot clean incomplete pronunciation data" }
            check(staging.mkdirs()) { "Cannot create pronunciation data directory" }
            status("Installing offline pronunciation rules from the app…")
            val records = mutableListOf<ModelFileRecord>()
            fun extract(path: String) {
                session.check()
                val children = assets.list(path).orEmpty()
                val file = child(staging, path)
                if (children.isNotEmpty()) {
                    check(file.isDirectory || file.mkdirs()) { "Cannot create pronunciation subdirectory" }
                    children.sorted().forEach { extract("$path/$it") }
                } else {
                    check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
                    val digest = MessageDigest.getInstance("SHA-256")
                    var size = 0L
                    assets.open(path).use { input ->
                        FileOutputStream(file).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                session.check()
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                                digest.update(buffer, 0, count)
                                size += count
                            }
                            output.fd.sync()
                        }
                    }
                    records += ModelFileRecord(path, size, digest.digest().hex())
                }
            }
            extract("espeak-ng-data")
            val rows = records.sortedBy { it.path }.joinToString("") { "${it.path}\t${it.size}\t${it.sha256}\n" }
            check(bytesHash(rows.toByteArray(Charsets.UTF_8)) == DATA_MANIFEST_SHA256) {
                "Bundled pronunciation data failed integrity verification; reinstall the app"
            }
            FileOutputStream(File(staging, ".complete")).use {
                it.write((DATA_MANIFEST_SHA256 + "\n" + rows).toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            session.check()
            check(!target.exists() || target.deleteRecursively()) { "Cannot replace damaged pronunciation data" }
            check(staging.renameTo(target)) { "Cannot atomically install pronunciation data" }
            status("Offline pronunciation rules installed")
            target
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun valid(directory: File, session: SpeechSession): Boolean {
        val marker = File(directory, ".complete")
        if (!marker.isFile || marker.length() > 100_000) return false
        return try {
            val lines = marker.readLines(Charsets.UTF_8)
            val rows = lines.drop(1).joinToString("\n", postfix = "\n")
            if (bytesHash(rows.toByteArray(Charsets.UTF_8)) != DATA_MANIFEST_SHA256) return false
            val actualFiles = directory.walkTopDown().filter { it.isFile && it != marker }
                .map { it.relativeTo(directory).invariantSeparatorsPath }.toSet()
            val records = ModelManifest.parse(lines, DATA_MANIFEST_SHA256, actualFiles) ?: return false
            for (record in records) {
                session.check()
                val file = child(directory, record.path)
                if (file.length() != record.size) return false
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().buffered().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        session.check()
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                }
                if (digest.digest().hex() != record.sha256) return false
            }
            true
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private val lock = Any()
        private const val DATA_MANIFEST_SHA256 = "3f9d1c7db78e9f4e882418ded8e1bb3d3df9c35213a599e72be2f1f7a08ec78e"

        fun phonemize(
            dataRoot: File, text: String, language: String, session: SpeechSession,
        ): Array<IntArray> = synchronized(lock) {
            session.check()
            check(piperPhonemizeInitialize(dataRoot.absolutePath) >= 0) {
                "Could not initialize offline eSpeak-NG pronunciation rules"
            }
            val result = piperPhonemizeText(text.replace('\u0000', ' '), language)
                ?: error("Offline phonemization failed for the selected language")
            try {
                val sentences = Array(result.numSentences) { result.getPhonemes(it) }
                    .filter { it.isNotEmpty() }.toTypedArray()
                session.check()
                check(sentences.isNotEmpty()) { "The selected offline voice could not pronounce this text" }
                sentences
            } finally {
                result.close()
            }
        }

        fun <T> exclusive(block: () -> T): T = synchronized(lock, block)
        private fun bytesHash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
        private fun child(root: File, path: String): File {
            check('\\' !in path && !path.startsWith('/') && path.split('/').none { it == ".." })
            return File(root, path).also {
                check(it.canonicalPath.startsWith(root.canonicalPath + File.separator)) {
                    "Unsafe pronunciation asset path"
                }
            }
        }
    }
}
