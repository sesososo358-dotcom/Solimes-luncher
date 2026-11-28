package com.solimes.launcher.core

import android.content.Context
import android.util.Log
import java.io.File

class RealGameRuntime(private val context: Context) {

    companion object {
        private const val TAG = "RealGameRuntime"
    }

    val installer: RuntimeInstaller = RuntimeInstaller(context)

    fun isReady(): Boolean = installer.isInstalled()

    fun missingSummary(): String? = installer.describeProblems()

    fun ensureReady(
        force: Boolean = false,
        onProgress: (InstallProgress) -> Unit = {}
    ) {
        installer.ensureInstalled(force = force, onProgress = onProgress)
    }

    fun buildEnvironment(
        gameDir: File = File(context.filesDir, "game"),
        extraEnv: Map<String, String> = emptyMap()
    ): Map<String, String> {
        val javaHome = installer.javaHome()
        val nativesDir = installer.nativesDir()
        val shimsDir = installer.shimsDir()

        val ldLibraryPath = listOf(
            File(javaHome, "lib/aarch64/jli").absolutePath,
            File(javaHome, "lib/aarch64/server").absolutePath,
            File(javaHome, "lib/aarch64").absolutePath,
            nativesDir.absolutePath,
            shimsDir.absolutePath
        ).joinToString(":")

        return buildMap {
            put("HOME", context.filesDir.absolutePath)
            put("JAVA_HOME", javaHome.absolutePath)
            put("SOLIMES_GAME_DIR", gameDir.absolutePath)
            put("SOLIMES_NATIVES_DIR", nativesDir.absolutePath)
            put("SOLIMES_SHIMS_DIR", shimsDir.absolutePath)
            put("LD_LIBRARY_PATH", ldLibraryPath)
            put("PATH", "${File(javaHome, "bin").absolutePath}:/system/bin:/vendor/bin")
            putAll(extraEnv)
        }
    }

    fun prepareLaunch(
        gameDir: File = File(context.filesDir, "game"),
        forceReinstall: Boolean = false,
        onProgress: (InstallProgress) -> Unit = {}
    ): Map<String, String> {
        ensureReady(force = forceReinstall, onProgress = onProgress)
        if (!gameDir.exists()) {
            gameDir.mkdirs()
        }
        val env = buildEnvironment(gameDir = gameDir)
        Log.d(TAG, "Runtime prepared. JAVA_HOME=${env["JAVA_HOME"]}, GAME_DIR=${env["SOLIMES_GAME_DIR"]}")
        return env
    }

    fun cancelPreparation() {
        installer.cancel()
    }
}
