package com.solimes.launcher

import android.graphics.Color
import android.os.Bundle
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.solimes.launcher.core.ClasspathBuilder
import com.solimes.launcher.core.EnvironmentBootstrapper
import com.solimes.launcher.core.GameSurfaceView
import com.solimes.launcher.core.LogCollector
import com.solimes.launcher.core.RealGameRuntime
import com.solimes.launcher.nativebridge.NativeBridge
import java.io.File

class GameActivity : ComponentActivity() {

    private lateinit var surfaceView: GameSurfaceView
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

        surfaceView = GameSurfaceView(this).apply {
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
        refreshLogUi()

        bindSurfaceCallbacks(surfaceView)
        launchGame("1.8.8")
    }

    private fun bindSurfaceCallbacks(view: GameSurfaceView) {
        view.onSurfaceReady = { surface, width, height ->
            NativeBridge.setSurface(surface, width, height)
            appendAndShow("NATIVE", "Surface ready: ${width}x${height}")
        }

        view.onSurfaceSizeChanged = { _, width, height ->
            NativeBridge.resizeSurface(width, height)
            appendAndShow("NATIVE", "Surface resized: ${width}x${height}")
        }

        view.onSurfaceDestroyedCallback = {
            NativeBridge.destroySurface()
            appendAndShow("NATIVE", "Surface destroyed")
        }
    }

    private fun launchGame(versionId: String) {
        val status = EnvironmentBootstrapper.checkAndPrepare(filesDir, versionId)
        if (!status.ready) {
            appendAndShow("ENV_CHECK", "Missing items: ${status.missingItems.joinToString(", ")}")
        }

        val jreDir = File(filesDir, "jre17")
        val nativesDir = File(filesDir, "natives")
        val shimsDir = File(filesDir, "shims")
        val workDir = File(filesDir, "minecraft")

        val gameRuntime = RealGameRuntime(
            jreDir = jreDir,
            nativesDir = nativesDir,
            shimsDir = shimsDir,
            workDir = workDir,
            renderer = "gl4es"
        )
        runtime = gameRuntime

        val classpath = ClasspathBuilder.build(
            File(workDir, "libraries"),
            File(workDir, "versions/$versionId")
        )

        if (classpath.isBlank()) {
            appendAndShow("WARN", "Classpath is empty! Check libraries and versions/$versionId")
        }

        val gameArgs = listOf(
            "-cp", classpath,
            "net.minecraft.client.main.Main",
            "--username", "Player",
            "--version", versionId,
            "--gameDir", workDir.absolutePath,
            "--assetsDir", File(workDir, "assets").absolutePath,
            "--assetIndex", "1.8",
            "--accessToken", "0",
            "--userProperties", "{}",
            "--userType", "legacy"
        )

        appendAndShow("LAUNCH", "Starting Minecraft $versionId...")

        gameRuntime.launch(
            versionId = versionId,
            gameArgs = gameArgs,
            lowEnd = true,
            onLog = { line ->
                logCollector.append("JAVA", line)
                logCollector.flushNativeLogs()
                refreshLogUi()
            },
            onFinished = { exitCode ->
                logCollector.flushNativeLogs()
                logCollector.append("SYSTEM", "Process finished with exit code: $exitCode")
                refreshLogUi()
            }
        )
    }

    private fun appendAndShow(source: String, message: String) {
        logCollector.append(source, message)
        logCollector.flushNativeLogs()
        refreshLogUi()
    }

    private fun refreshLogUi() {
        val tail = logCollector.readTail(80).joinToString("\n")
        runOnUiThread {
            logTextView.text = tail
            logScrollView.post {
                logScrollView.fullScroll(ScrollView.FOCUS_DOWN)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (::logCollector.isInitialized) {
            logCollector.flushNativeLogs()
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
