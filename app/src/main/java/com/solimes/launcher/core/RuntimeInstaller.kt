package com.solimes.launcher.core

import android.content.Context
import android.util.Log
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

const val RELEASE_BASE_URL: String =
    "https://github.com/Solimes-launcher/Solimes-luncher/releases/download/runtime-v1"

private val EXPECTED_SHA256: Map<RuntimePackage, String> = mapOf(
    RuntimePackage.JRE8 to "",
    RuntimePackage.NATIVES to "",
    RuntimePackage.SHIMS to ""
)

enum class RuntimePackage(
    val zipName: String,
    val relativeDir: String,
    val displayName: String
) {
    JRE8("jre8-arm64.zip", "runtime/java-8", "Java 8 (arm64)"),
    NATIVES("natives-arm64.zip", "runtime/natives/arm64-v8a", "Native libraries (LWJGL / GL)"),
    SHIMS("shims.zip", "runtime/shims", "Shims")
}

enum class InstallStage { CHECKING, DOWNLOADING, VERIFYING, EXTRACTING, FINALIZING, DONE }

data class InstallProgress(
    val pkg: RuntimePackage,
    val stage: InstallStage,
    val bytesDone: Long,
    val bytesTotal: Long,
    val packageIndex: Int,
    val packageCount: Int
) {
    val fraction: Float
        get() = if (bytesTotal > 0) (bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f) else -1f

    val overallFraction: Float
        get() {
            val f = if (fraction < 0f) 0f else fraction
            return ((packageIndex + f) / packageCount).coerceIn(0f, 1f)
        }
}

class RuntimeInstallException(
    val pkg: RuntimePackage?,
    message: String,
    cause: Throwable? = null
) : IOException(
    (if (pkg != null) "[${pkg.displayName}] " else "") + message,
    cause
)

class InstallCancelledException : RuntimeException("Runtime installation cancelled")

class RuntimeInstaller(private val context: Context) {

    companion object {
        private const val TAG = "RuntimeInstaller"
        private const val BUFFER_SIZE = 64 * 1024
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val MAX_REDIRECTS = 6
        private const val MAX_ENTRIES = 100_000
        private const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024
        private const val MIN_FREE_MARGIN = 64L * 1024 * 1024
        private const val MARKER_NAME = ".solimes-installed"

        private val LOCK = Any()
    }

    @Volatile
    private var cancelled = false

    private val baseDir: File get() = context.filesDir
    private val downloadsDir: File get() = File(baseDir, "runtime/.downloads")

    fun targetDir(pkg: RuntimePackage): File = File(baseDir, pkg.relativeDir)
    fun javaHome(): File = targetDir(RuntimePackage.JRE8)
    fun nativesDir(): File = targetDir(RuntimePackage.NATIVES)
    fun shimsDir(): File = targetDir(RuntimePackage.SHIMS)

    fun localZipCandidates(pkg: RuntimePackage): List<File> = listOfNotNull(
        context.getExternalFilesDir(null)?.let { File(it, "solimes/packages/${pkg.zipName}") },
        File(baseDir, "solimes/packages/${pkg.zipName}")
    )

    fun cancel() {
        cancelled = true
    }

    fun isInstalled(pkg: RuntimePackage): Boolean {
        val dir = targetDir(pkg)
        if (!dir.isDirectory) return false
        if (!File(dir, MARKER_NAME).isFile) return false
        return validateContents(pkg, dir) == null
    }

    fun isInstalled(): Boolean = RuntimePackage.values().all { isInstalled(it) }

    fun missingPackages(): List<RuntimePackage> =
        RuntimePackage.values().filter { !isInstalled(it) }

    fun describeProblems(): String? {
        val problems = RuntimePackage.values().mapNotNull { pkg ->
            val dir = targetDir(pkg)
            when {
                !dir.isDirectory ->
