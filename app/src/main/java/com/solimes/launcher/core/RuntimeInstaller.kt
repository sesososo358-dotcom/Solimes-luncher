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
                else -> validateContents(pkg, dir)?.let { "${pkg.displayName}: missing $it" }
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
                        report(InstallStage.VERIFYING, 0, 0, always = true)
                        info = verifyZip(pkg, local)
                        zip = local
                    } catch (e: RuntimeInstallException) {
                        if (localZip != null) throw e
                        Log.w(TAG, "Local ${local.path} is invalid, falling back to download: ${e.message}")
                    }
                }

                if (zip == null) {
                    part.delete()
                    download(pkg, "$RELEASE_BASE_URL/${pkg.zipName}", part) { done, total ->
                        report(InstallStage.DOWNLOADING, done, total)
                    }
                    report(InstallStage.VERIFYING, 0, 0, always = true)
                    info = verifyZip(pkg, part)
                    zip = part
                }

                val needed = info!!.totalUncompressed + MIN_FREE_MARGIN
                if (parent.usableSpace < needed) {
                    throw RuntimeInstallException(
                        pkg,
                        "Not enough free storage (need ~${needed / (1024 * 1024)} MB)"
                    )
                }

                tmp.deleteRecursively()
                if (!tmp.mkdirs()) throw RuntimeInstallException(pkg, "Cannot create temp dir: $tmp")

                extractZip(pkg, zip!!, tmp, info.totalUncompressed) { done, total ->
                    report(InstallStage.EXTRACTING, done, total)
                }

                report(InstallStage.FINALIZING, 0, 0, always = true)
                var problem = validateContents(pkg, tmp)
                if (problem != null && flattenSingleRoot(tmp)) {
                    problem = validateContents(pkg, tmp)
                }
                if (problem != null) {
                    throw RuntimeInstallException(
                        pkg,
                        "Package extracted but is missing required file: $problem"
                    )
                }

                markExecutables(tmp)
                writeMarker(pkg, tmp, zip, info)

                old.deleteRecursively()
                if (target.exists() && !target.renameTo(old)) {
                    throw RuntimeInstallException(pkg, "Cannot replace existing install at $target")
                }
                if (!tmp.renameTo(target)) {
                    if (old.exists()) old.renameTo(target)
                    throw RuntimeInstallException(pkg, "Cannot move extracted files into place")
                }
                old.deleteRecursively()

                report(InstallStage.DONE, 1, 1, always = true)
            } catch (e: InstallCancelledException) {
                cleanupAfterFailure(target, tmp, old, part)
                throw e
            } catch (e: Throwable) {
                cleanupAfterFailure(target, tmp, old, part)
                if (e is RuntimeInstallException) throw e
                throw RuntimeInstallException(pkg, e.message ?: e.javaClass.simpleName, e)
            } finally {
                part.delete()
            }
        }
    }

    fun uninstall() {
        synchronized(LOCK) {
            RuntimePackage.values().forEach {
                val t = targetDir(it)
                t.deleteRecursively()
                File(t.parentFile, t.name + ".tmp").deleteRecursively()
                File(t.parentFile, t.name + ".old").deleteRecursively()
            }
            downloadsDir.deleteRecursively()
        }
    }

    private fun download(
        pkg: RuntimePackage,
        url: String,
        dest: File,
        onBytes: (done: Long, total: Long) -> Unit
    ) {
        if (!url.startsWith("https://")) {
            throw RuntimeInstallException(pkg, "Only https downloads are allowed: $url")
        }

        var current = url
        var redirects = 0
        while (true) {
            checkCancelled()
            val conn = try {
                (URL(current).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    setRequestProperty("User-Agent", "SolimesLauncher")
                    setRequestProperty("Accept-Encoding", "identity")
                }
            } catch (e: IOException) {
                throw RuntimeInstallException(pkg, "Cannot open connection to $current", e)
            }

            try {
                val code = try {
                    conn.responseCode
                } catch (e: IOException) {
                    throw RuntimeInstallException(pkg, "Network error while contacting server: ${e.message}", e)
                }

                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")
                        ?: throw RuntimeInstallException(pkg, "Redirect ($code) without Location header")
                    val next = URL(URL(current), location).toString()
                    if (!next.startsWith("https://")) {
                        throw RuntimeInstallException(pkg, "Redirect to non-https URL refused")
                    }
                    if (++redirects > MAX_REDIRECTS) {
                        throw RuntimeInstallException(pkg, "Too many redirects")
                    }
                    current = next
                    continue
                }

                if (code != HttpURLConnection.HTTP_OK) {
                    val hint = if (code == 404) " (file not found, check RELEASE_BASE_URL and asset name ${pkg.zipName})" else ""
                    throw RuntimeInstallException(pkg, "Download failed: HTTP $code$hint")
                }

                val total = conn.contentLengthLong
                var written = 0L
                conn.inputStream.use { input ->
                    FileOutputStream(dest).use { out ->
                        copyStream(input, out) { n ->
                            written += n
                            onBytes(written, total)
                        }
                        out.fd.sync()
                    }
                }
                if (total > 0 && written != total) {
                    throw RuntimeInstallException(
                        pkg,
                        "Download incomplete ($written of $total bytes)"
                    )
                }
                onBytes(written, if (total > 0) total else written)
                return
            } finally {
                conn.disconnect()
            }
        }
    }

    private data class ZipInfo(val entryCount: Int, val totalUncompressed: Long, val sha256: String)

    private fun verifyZip(pkg: RuntimePackage, file: File): ZipInfo {
        if (!file.isFile || file.length() <= 0L) {
            throw RuntimeInstallException(pkg, "Package file is missing or empty: ${file.name}")
        }

        val sha = try {
            sha256(file)
        } catch (e: IOException) {
            throw RuntimeInstallException(pkg, "Cannot read ${file.name}", e)
        }

        val expected = EXPECTED_SHA256[pkg].orEmpty().trim()
        if (expected.isNotEmpty() && !expected.equals(sha, ignoreCase = true)) {
            throw RuntimeInstallException(
                pkg,
                "Checksum mismatch for ${file.name} (expected $expected, got $sha)"
            )
        }

        var count = 0
        var total = 0L
        try {
            ZipFile(file).use { zf ->
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    count++
                    if (count > MAX_ENTRIES) {
                        throw RuntimeInstallException(pkg, "Archive has too many entries")
                    }
                    if (e.size > 0) total += e.size
                    if (total > MAX_TOTAL_BYTES) {
                        throw RuntimeInstallException(pkg, "Archive is too large when extracted")
                    }
                }
            }
        } catch (e: RuntimeInstallException) {
            throw e
        } catch (e: Exception) {
            throw RuntimeInstallException(pkg, "${file.name} is not a valid zip file: ${e.message}", e)
        }

        if (count == 0) throw RuntimeInstallException(pkg, "${file.name} is an empty archive")
        return ZipInfo(count, total, sha)
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(BUFFER_SIZE)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                checkCancelled()
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun extractZip(
        pkg: RuntimePackage,
        zip: File,
        dest: File,
        expectedTotal: Long,
        onBytes: (done: Long, total: Long) -> Unit
    ) {
        val destCanonical = dest.canonicalFile
        val destPrefix = destCanonical.path + File.separator
        var written = 0L
        var entries = 0

        ZipInputStream(BufferedInputStream(FileInputStream(zip), BUFFER_SIZE)).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                checkCancelled()
                if (++entries > MAX_ENTRIES) {
                    throw RuntimeInstallException(pkg, "Archive has too many entries")
                }

                val name = entry.name.replace('\\', '/')

                if (name.startsWith("__MACOSX/") || name.endsWith(".DS_Store")) {
                    zis.closeEntry()
                    entry = zis.nextEntry
                    continue
                }

                if (name.startsWith("/") || name.contains('\u0000') ||
                    name.split('/').any { it == ".." }
                ) {
                    throw RuntimeInstallException(pkg, "Unsafe path in archive refused: $name")
                }

                val out = File(destCanonical, name).canonicalFile
                if (out.path != destCanonical.path && !out.path.startsWith(destPrefix)) {
                    throw RuntimeInstallException(pkg, "Zip Slip attempt refused: $name")
                }

                if (entry.isDirectory) {
                    if (!out.isDirectory && !out.mkdirs()) {
                        throw RuntimeInstallException(pkg, "Cannot create directory: $name")
                    }
                } else {
                    val outParent = out.parentFile
                    if (outParent != null && !outParent.isDirectory && !outParent.mkdirs()) {
                        throw RuntimeInstallException(pkg, "Cannot create directory for: $name")
                    }
                    FileOutputStream(out).use { fos ->
                        copyStream(zis, fos) { n ->
                            written += n
                            if (written > MAX_TOTAL_BYTES) {
                                throw RuntimeInstallException(pkg, "Archive expands beyond the allowed size")
                            }
                            onBytes(written, expectedTotal)
                        }
                    }
                }

                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        onBytes(written, if (expectedTotal > 0) expectedTotal else written)
    }

    private fun validateContents(pkg: RuntimePackage, dir: File): String? = when (pkg) {
        RuntimePackage.JRE8 ->
            if (findFile(dir, 7) { it.name == "libjvm.so" } == null) "libjvm.so (lib/aarch64/server or client)" else null

        RuntimePackage.NATIVES ->
            if (findFile(dir, 4) { it.name.endsWith(".so") } == null) "native libraries (*.so)" else null

        RuntimePackage.SHIMS ->
            if (findFile(dir, 4) { it.name != MARKER_NAME } == null) "shim files" else null
    }

    private fun findFile(dir: File, maxDepth: Int, predicate: (File) -> Boolean): File? =
        dir.walkTopDown().maxDepth(maxDepth).firstOrNull { it.isFile && predicate(it) }

    private fun flattenSingleRoot(dir: File): Boolean {
        val children = dir.listFiles() ?: return false
        if (children.size != 1 || !children[0].isDirectory) return false
        val root = children[0]
        val staging = File(dir, ".flatten-" + System.nanoTime())
        if (!root.renameTo(staging)) return false
        val items = staging.listFiles() ?: return false
        for (item in items) {
            if (!item.renameTo(File(dir, item.name))) return false
        }
        staging.deleteRecursively()
        return true
    }

    private fun markExecutables(dir: File) {
        dir.walkTopDown().filter { it.isFile }.forEach { f ->
            val inBin = f.parentFile?.name == "bin"
            val special = f.name == "java" || f.name == "jspawnhelper" || f.name == "jexec"
            if (inBin || special) {
                f.setReadable(true, false)
                if (!f.setExecutable(true, false)) {
                    Log.w(TAG, "Could not set executable: ${f.path}")
                }
            }
        }
    }

    private fun writeMarker(pkg: RuntimePackage, dir: File, zip: File, info: ZipInfo) {
        val props = Properties().apply {
            setProperty("package", pkg.zipName)
            setProperty("sha256", info.sha256)
            setProperty("entries", info.entryCount.toString())
            setProperty("installedAt", System.currentTimeMillis().toString())
            setProperty("source", zip.name)
        }
        FileOutputStream(File(dir, MARKER_NAME)).use { props.store(it, "Solimes runtime package") }
    }

    private fun recoverLeftovers(target: File, tmp: File, old: File) {
        if (tmp.exists()) tmp.deleteRecursively()
        if (old.exists()) {
            if (!target.exists()) old.renameTo(target) else old.deleteRecursively()
        }
    }

    private fun cleanupAfterFailure(target: File, tmp: File, old: File, part: File) {
        try {
            tmp.deleteRecursively()
            part.delete()
            if (!target.exists() && old.exists()) old.renameTo(target)
        } catch (e: Exception) {
            Log.w(TAG, "Cleanup after failure failed", e)
        }
    }

    private fun checkCancelled() {
        if (cancelled) throw InstallCancelledException()
    }

    private inline fun copyStream(input: InputStream, output: OutputStream, onBytes: (Int) -> Unit) {
        val buf = ByteArray(BUFFER_SIZE)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            checkCancelled()
            output.write(buf, 0, n)
            onBytes(n)
        }
    }

    private class Throttle {
        private var last = 0L
        fun ready(): Boolean {
            val now = System.currentTimeMillis()
            if (now - last >= 100L) {
                last = now
                return true
            }
            return false
        }
    }
}
