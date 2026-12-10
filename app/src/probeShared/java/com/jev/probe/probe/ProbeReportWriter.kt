package com.jev.probe.probe

import java.io.File
import java.util.UUID

class ProbeReportWriter(private val filesDir: File) {
    fun write(report: ProbeReport): File {
        val directory = File(filesDir, "probe/reports")
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create probe report directory" }
        val target = File(directory, "${report.group}_${report.targetKind.name}_${report.capturedAtEpochMs}_${UUID.randomUUID()}.json")
        val temporary = File.createTempFile("probe_", ".tmp", directory)
        try {
            temporary.writeText(ProbeReportJson.encode(report), Charsets.UTF_8)
            check(temporary.renameTo(target)) { "Cannot commit probe report" }
            return target
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }
}
