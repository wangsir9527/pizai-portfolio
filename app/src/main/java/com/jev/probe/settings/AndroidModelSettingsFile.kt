package com.jev.probe.settings

import android.util.AtomicFile
import java.io.File
import java.io.FileOutputStream

class AndroidModelSettingsFile internal constructor(
    private val atomic: ModelSettingsAtomicFile
) : ModelSettingsFile {
    constructor(path: File) : this(AndroidAtomicFile(path))

    override fun exists(): Boolean = atomic.baseFile.exists()

    override fun read(): ByteArray? = if (!exists()) null else atomic.readFully()

    override fun replace(content: ByteArray) = atomic.replace(content)

    override fun restore(previous: ByteArray?): Boolean = try {
        if (previous == null) {
            atomic.delete()
            !exists()
        } else {
            val current = runCatching { read() }.getOrNull()
            if (current == null || !current.contentEquals(previous)) replace(previous)
            read()?.contentEquals(previous) == true
        }
    } catch (_: Exception) {
        false
    }

    override fun clearToTombstone(): Boolean = try {
        atomic.delete()
        atomic.replace(CLEARED_BYTES)
        isExactTombstone()
    } catch (_: Exception) {
        false
    }

    override fun isExactTombstone(): Boolean = try {
        read()?.contentEquals(CLEARED_BYTES) == true &&
            !sidecar(".new").exists() && !sidecar(".bak").exists()
    } catch (_: Exception) {
        false
    }

    private fun sidecar(suffix: String) = File(atomic.baseFile.path + suffix)
}

internal interface ModelSettingsAtomicFile {
    val baseFile: File
    fun readFully(): ByteArray
    fun replace(content: ByteArray)
    fun delete()
}

private class AndroidAtomicFile(path: File) : ModelSettingsAtomicFile {
    private val atomic = AtomicFile(path)
    override val baseFile: File get() = atomic.baseFile
    override fun readFully(): ByteArray = atomic.readFully()
    override fun delete() = atomic.delete()

    override fun replace(content: ByteArray) {
        var stream: FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            stream.write(content)
            atomic.finishWrite(stream)
            stream = null
        } catch (error: Exception) {
            stream?.let(atomic::failWrite)
            throw error
        }
    }
}
