package com.solimes.launcher

import android.graphics.Color
import android.os.Bundle
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.solimes.launcher.core.ClasspathBuilder
import com.solimes.launcher.core.GameSurfaceView
import com.solimes.launcher.core.LogCollector
import com.solimes.launcher.core.RealGameRuntime
import java.io.File

class GameActivity : ComponentActivity() {

    private lateinit var logTextView: TextView
    private lateinit var logScrollView: ScrollView
    private lateinit var logCollector: LogCollector
    private var runtime: RealGameRuntime? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val rootLayout = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.BLACK)
        }

        val surfaceView = GameSurfaceView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        logTextView = TextView(this).apply {
            setTextColor(Color.GREEN)
            textSize = 11f
            setBackgroundColor(Color.parseColor("#AA000000"))
            setPadding(16, 16, 16, 16)
        }

        logScrollView = ScrollView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(logTextView)
        }

        rootLayout.addView(surfaceView)
        rootLayout.addView(logScrollView)
        setContentView(rootLayout)

        logCollector = LogCollector(File(filesDir, "logs/latest_launch.log"))
        logCollector.clear()
        logCollector.flushNativeLogs()

        val versionId = "1.20.1"
        val workDir = File(filesDir, "minecraft")
        val classpath = ClasspathBuilder.build(
            File(workDir, "libraries"),
            File(workDir, "versions/$versionId")
        )

        val gameRuntime = RealGameRuntime(
            jreDir = File(filesDir, "jre17"),
            nativesDir = File(filesDir, "natives"),
            shimsDir = File(filesDir, "shims"),
            workDir = workDir,
            renderer = "gl4es"
        )
        runtime = gameRuntime

        val gameArgs = listOf(
            "-cp", classpath,
            "net.minecraft.client.main.Main",
            "--username", "Player",
            "--version", versionId,
            "--gameDir", workDir.absolutePath,
            "--assetsDir", File(workDir, "assets").absolutePath,
            "--assetIndex", "5",
            "--accessToken", "0",
            "--userType", "legacy"
        )

        gameRuntime.launch(
            versionId = versionId,
            gameArgs = gameArgs,
            lowEnd = true,
            onLog = { line ->
                logCollector.append("JAVA", line)
                logCollector.flushNativeLogs()
                refreshLogs()
            },
            onFinished = { exitCode ->
                logCollector.flushNativeLogs()
                logCollector.append("SYSTEM", "Process finished with exit code: $exitCode")
                refreshLogs()
            }
        )
    }

    private fun refreshLogs() {
        val text = logCollector.readTail(80).joinToString("\n")
        runOnUiThread {
            logTextView.text = text
            logScrollView.post { logScrollView.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    override fun onDestroy() {
        runtime?.stop()
        if (::logCollector.isInitialized) {
            logCollector.flushNativeLogs()
        }
        super.onDestroy()
    }
}
