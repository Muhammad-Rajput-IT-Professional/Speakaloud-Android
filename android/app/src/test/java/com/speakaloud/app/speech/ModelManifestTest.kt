package com.speakaloud.app.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelManifestTest {
    private val archiveHash = "a".repeat(64)
    private val fileHash = "b".repeat(64)
    private val rows = listOf(archiveHash,
        "tokens.txt\t921\t$fileHash",
        "LICENSE\t100\t$fileHash",
        "model.onnx\t18579713\t$fileHash")
    private val files = setOf("tokens.txt", "LICENSE", "model.onnx")

    @Test fun truncatedCompletionMarkerCannotLeaveExistingModelFileUnverified() {
        assertNull(ModelManifest.parse(rows.dropLast(1), archiveHash, files))
        assertEquals(files, ModelManifest.parse(rows, archiveHash, files)!!.map { it.path }.toSet())
    }

    @Test fun missingOrDuplicateManifestEntriesCannotMasqueradeAsCompleteInstallation() {
        assertNull(ModelManifest.parse(rows, archiveHash, files - "model.onnx"))
        assertNull(ModelManifest.parse(rows + rows.last(), archiveHash, files))
        assertNull(ModelManifest.parse(rows, "c".repeat(64), files))
    }
}
