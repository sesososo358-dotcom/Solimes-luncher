package com.solimes.launcher.core

import com.solimes.launcher.nativebridge.NativeBridge
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

class JavaRunner(
    private val jreDir: File,
    private val nativesDir: File,
    private val shimsDir: File,
    private val workDir: File,
    private val renderer: String = "gl4es"
) {
    @Volatile
    private var process: Process? = null

    fun start(
        jvmArgs: List<String>,
        gameArgs: List<String>,
        onLine: (String) -> Unit = {},
        onExit: (Int) -> Unit = {}
    ) {
        stop()

        val javaBin = File(jreDir, "bin/java")
        if (!javaBin.exists()) {
            val msg = "Java binary not found: ${javaBin.absolutePath}"
            NativeBridge.log(2, msg)
            onLine(msg)
            onExit(-1)
            return
        }
        javaBin.setExecutable(true, false)

        val env = RuntimeEnvironment.build(
            jreDir = jreDir,
            nativesDir = nativesDir,
            shimsDir = shimsDir,
            workDir = workDir,
            renderer = renderer
        )

        val javaLibPath = RuntimeEnvironment.buildJavaLibraryPath(
            nativesDir = nativesDir,
            shimsDir = shimsDir,
            jreDir = jreDir
        )

        val fullCommand = buildList {
            add(javaBin.absolutePath)
            add("-Djava.library.path=$javaLibPath")
            addAll(jvmArgs)
            addAll(gameArgs)
        }

        Thread {
            try {
                workDir.mkdirs()
                val pb = ProcessBuilder(fullCommand)
                    .directory(workDir)
                    .redirectErrorStream(true)

                pb.environment().putAll(env)

                val proc = pb.start()
                process = proc

                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val current = line ?: continue
                        NativeBridge.log(0, current)
                        onLine(current)
                    }
                }

                val exitCode = proc.waitFor()
                process = null
                NativeBridge.log(if (exitCode == 0) 0 else 2, "Java exited with code: $exitCode")
                onExit(exitCode)
            } catch (e: Exception) {
                process = null
                val err = "Java launch failed: ${e.message}"
                NativeBridge.log(2, err)
                onLine(err)
                onExit(-1)
            }
        }.start()
    }

    fun stop() {
        process?.let { proc ->
            proc.destroyForcibly()
        }
        process = null
    }
}
