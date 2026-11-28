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
                !dir.isDirectory -> "${pkg.displayName}: not installed"
                !File(dir, MARKER_NAME).isFile -> "${pkg.displayName}: incomplete install"
                else -> validateContents(pkg, dir)?.let { "${pkg.displayName}: missing$it" }
            }
        }
        return if (problems.isEmpty()) null else problems.joinToString("\n")
    }

    fun ensureInstalled(
        force: Boolean = false,
        onProgress: (InstallProgress) -> Unit = {}
    ) {
        if (!force && isInstalled()) return
        installAll(force = force, onProgress = onProgress)
    }

    fun installAll(
        force: Boolean = false,
        onProgress: (InstallProgress) -> Unit = {}
    ) {
        cancelled = false
        val packages = RuntimePackage.values()
        packages.forEachIndexed { index, pkg ->
            installPackage(pkg, null, force, index, packages.size, onProgress)
        }
    }

    fun installPackage(
        pkg: RuntimePackage,
        localZip: File? = null,
        force: Boolean = false,
        packageIndex: Int = 0,
        packageCount: Int = 1,
        onProgress: (InstallProgress) -> Unit = {}
    ) {
        synchronized(LOCK) {
            val throttle = Throttle()
            fun report(stage: InstallStage, done: Long, total: Long, always: Boolean = false) {
                if (always || throttle.ready()) {
                    onProgress(InstallProgress(pkg, stage, done, total, packageIndex, packageCount))
                }
            }

            val target = targetDir(pkg)
            val parent = target.parentFile
                ?: throw RuntimeInstallException(pkg, "Invalid target path: $target")
            val tmp = File(parent, target.name + ".tmp")
            val old = File(parent, target.name + ".old")
            val part = File(downloadsDir, pkg.zipName + ".part")

            report(InstallStage.CHECKING, 0, 0, always = true)
            recoverLeftovers(target, tmp, old)

            if (!force && isInstalled(pkg)) {
                report(InstallStage.DONE, 1, 1, always = true)
                return@synchronized
            }

            try {
                parent.mkdirs()
                downloadsDir.mkdirs()
                checkCancelled()

                var zip: File? = null
                var info: ZipInfo? = null

                val local = localZip ?: localZipCandidates(pkg).firstOrNull { it.isFile && it.length() > 0 }
                if (local != null) {
                    try {
                        report
