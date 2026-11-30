package com.solimes.launcher.core

import java.io.File

object EnvironmentBootstrapper {

    data class Status(
        val ready: Boolean,
        val missingItems: List<String>
    )

    fun checkAndPrepare(filesDir: File, versionId: String = "1.20.1"): Status {
        val jreDir = File(filesDir, "jre17")
        val nativesDir = File(filesDir, "natives")
        val shimsDir = File(filesDir, "shims")
        val librariesDir = File(filesDir, "minecraft/libraries")
        val versionDir = File(filesDir, "minecraft/versions/$versionId")

        val missing = mutableListOf<String>()

        val javaBin = File(jreDir, "bin/java")
        if (!javaBin.exists()) {
            missing.add("jre17/bin/java")
        } else {
            javaBin.setExecutable(true, false)
        }

        if (!nativesDir.exists() || nativesDir.listFiles().isNullOrEmpty()) {
            missing.add("natives (empty or missing)")
        }

        if (!shimsDir.exists() || shimsDir.listFiles().isNullOrEmpty()) {
            missing.add("shims (empty or missing)")
        }

        if (!librariesDir.exists()) {
            missing.add("minecraft/libraries")
        }

        if (!versionDir.exists()) {
            missing.add("minecraft/versions/$versionId")
        }

        return Status(
            ready = missing.isEmpty(),
            missingItems = missing
        )
    }
}
