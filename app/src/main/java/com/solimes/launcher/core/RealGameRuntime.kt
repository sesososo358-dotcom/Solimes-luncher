package com.solimes.launcher.core

import com.solimes.launcher.nativebridge.NativeBridge
import java.io.File

class RealGameRuntime(
    private val jreDir: File,
    private val nativesDir: File,
    private val shimsDir: File,
    private val workDir: File,
    private val renderer: String = "gl4es"
) {
    private val runner = JavaRunner(
        jreDir = jreDir,
        nativesDir = nativesDir,
        shimsDir = shimsDir,
        workDir = workDir,
        renderer = renderer
    )

    fun launch(
        versionId: String,
        gameArgs: List<String>,
        lowEnd: Boolean = true,
        onLog: (String) -> Unit = {},
        onFinished: (Int) -> Unit = {}
    ) {
        if (!NativeBridge.ensureLoaded()) {
            val msg = "Failed to load libsolimes_native.so"
            onLog(msg)
            onFinished(-1)
            return
        }

        val recommendedHeap = NativeBridge.recommendedHeapMb(versionId).takeIf { it > 0 } ?: 1024
        val jvmArgs = NativeBridge.jvmArgs(versionId, recommendedHeap, lowEnd)

        NativeBridge.log(0, "Launching $versionId with heap=${recommendedHeap}MB, renderer=$renderer")

        runner.start(
            jvmArgs = jvmArgs,
            gameArgs = gameArgs,
            onLine = onLog,
            onExit = onFinished
        )
    }

    fun stop() {
        runner.stop()
    }
}
