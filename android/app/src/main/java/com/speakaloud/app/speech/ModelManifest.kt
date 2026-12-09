package com.speakaloud.app.speech

internal data class ModelFileRecord(val path: String, val size: Long, val sha256: String)

internal object ModelManifest {
    fun parse(
        lines: List<String>, archiveSha256: String, actualFiles: Set<String>,
    ): List<ModelFileRecord>? {
        if (lines.firstOrNull() != archiveSha256) return null
        val records = mutableListOf<ModelFileRecord>()
        val paths = mutableSetOf<String>()
        for (line in lines.drop(1)) {
            val fields = line.split('\t')
            if (fields.size != 3) return null
            val path = fields[0]
            val size = fields[1].toLongOrNull() ?: return null
            if (path.isBlank() || path.startsWith('/') || '\\' in path ||
                path.split('/').any { it.isEmpty() || it == "." || it == ".." } ||
                size < 0 || !fields[2].matches(Regex("[a-f0-9]{64}")) || !paths.add(path)
            ) return null
            records += ModelFileRecord(path, size, fields[2])
        }
        // A syntactically valid but truncated marker must not leave any model bytes unverified.
        return records.takeIf { it.isNotEmpty() && paths == actualFiles }
    }
}
