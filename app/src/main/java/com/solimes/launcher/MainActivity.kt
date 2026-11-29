package com.solimes.launcher

import android.os.Bundle
import androidx.activity.ComponentActivity
import com.solimes.launcher.core.GameSurfaceView
import com.solimes.launcher.core.LogCollector
import com.solimes.launcher.core.RealGameRuntime
import java.io.File

class GameActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val surfaceView = GameSurfaceView(this)
        setContentView(surfaceView)

        val logCollector = LogCollector(File(filesDir, "logs/latest_launch.log"))
        logCollector.clear()
        logCollector.flushNativeLogs()

        val runtime = RealGameRuntime(
            jreDir = File(filesDir, "jre17"),
            nativesDir = File(filesDir, "natives"),
            shimsDir = File(filesDir, "shims"),
            workDir = File(filesDir, "minecraft"),
            renderer = "gl4es"
        )

        val gameArgs = listOf(
            "-cp", "path/to/jars/*",
            "net.minecraft.client.main.Main"
        )

        runtime.launch(
            versionId = "1.20.1",
            gameArgs = gameArgs,
            lowEnd = true,
            onLog = { line ->
                logCollector.append("JAVA", line)
                logCollector.flushNativeLogs()
            },
            onFinished = { exitCode ->
                logCollector.flushNativeLogs()
                logCollector.append("SYSTEM", "Process finished with exit code: $exitCode")
            }
        )
    }
}
