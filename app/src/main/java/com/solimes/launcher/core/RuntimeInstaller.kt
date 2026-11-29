package com.solimes.launcher.core.runtime

import android.content.Context
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

enum class RuntimePackage(
    val zipName: String,
    val relativeDir: String,
    val displayName: String
) {
    JRE17("jre17-arm64.zip", "runtime/java-17", "Java 17 (arm64)"),
    NATIVES("natives-arm64.zip", "runtime/natives/arm64-v8a", "Native libraries (LWJGL / GL)"),
    SHIMS("shims.zip", "runtime/shims", "Shims")
}

data class RuntimeInstallProgress(
    val currentPackage: RuntimePackage,
    val packageIndex: Int,
    val totalPackages: Int,
    val stage: String,
    val bytesDownloaded: Long,
    val totalBytes: Long
)

class RuntimeInstaller(
    private val context: Context,
    private val releaseBaseUrl: String =
        "https://github.com/sesososo350-dotcom/Solimes-luncher/releases/download/runtime-v1"
) {

    companion object {
        val EXPECTED_SHA256: Map<RuntimePackage, String> = mapOf(
            RuntimePackage.JRE17 to "",
            RuntimePackage.NATIVES to "",
            RuntimePackage.SHIMS to ""
        )
    }

    private val cleanBaseUrl: String
        get() = releaseBaseUrl.trim().trimEnd('/')

    private val baseRuntimeRoot: File
        get() = File(context.filesDir, "solimes_runtime").apply { mkdirs() }

    private val downloadCacheDir: File
        get() = File(context.cacheDir, "runtime_downloads").apply { mkdirs() }

    fun targetDir(pkg: RuntimePackage): File =
        File(baseRuntimeRoot, pkg.relativeDir).apply { mkdirs() }

    fun javaHome(): File = targetDir(RuntimePackage.JRE17)

    fun nativesDir(): File = targetDir(RuntimePackage.NATIVES)

    fun shimsDir(): File = targetDir(RuntimePackage.SHIMS)

    fun isInstalled(pkg: RuntimePackage): Boolean = isPackageInstalled(pkg)

    fun isPackageInstalled(pkg: RuntimePackage): Boolean {
        val dir = targetDir(pkg)
        if (!dir.exists() || !dir.isDirectory) return false

        return when (pkg) {
            RuntimePackage.JRE17 -> {
                val hasJava = dir.walkTopDown().any { it.isFile && it.name == "java" }
                val hasLibJvm = dir.walkTopDown().any { it.isFile && it.name == "libjvm.so" }
                hasJava && hasLibJvm
            }
            RuntimePackage.NATIVES,
            RuntimePackage.SHIMS -> {
                dir.walkTopDown().any { it.isFile && it.name.endsWith(".so") }
            }
        }
    }

    fun isAllInstalled(): Boolean =
        RuntimePackage.entries.all { isPackageInstalled(it) }

    fun installAll(
        forceReinstall: Boolean = false,
        onProgress: ((RuntimeInstallProgress) -> Unit)? = null
    ): Result<Unit> = runCatching {
        val packages = RuntimePackage.entries
        packages.forEachIndexed { index, pkg ->
            val pkgNum = index + 1
            if (!forceReinstall && isPackageInstalled(pkg)) {
                onProgress?.invoke(
                    RuntimeInstallProgress(
                        currentPackage = pkg,
                        packageIndex = pkgNum,
                        totalPackages = packages.size,
                        stage = "مثبّت مسبقاً: ${pkg.displayName}",
                        bytesDownloaded = 0L,
                        totalBytes = 0L
                    )
                )
                return@forEachIndexed
            }

            val zipFile = File(downloadCacheDir, pkg.zipName)
            if (zipFile.exists()) {
                zipFile.delete()
            }

            downloadFile(
                urlStr = "$cleanBaseUrl/${pkg.zipName}",
                outFile = zipFile
            ) { downloaded, total ->
                onProgress?.invoke(
                    RuntimeInstallProgress(
                        currentPackage = pkg,
                        packageIndex = pkgNum,
                        totalPackages = packages.size,
                        stage = "جاري تحميل ${pkg.displayName}...",
                        bytesDownloaded = downloaded,
                        totalBytes = total
                    )
                )
            }

            check(zipFile.exists() && zipFile.length() > 0L) {
                "تم تحميل ملف فارغ أو تالف: ${pkg.zipName}"
            }

            val expectedHash = EXPECTED_SHA256[pkg].orEmpty().trim()
            if (expectedHash.isNotEmpty()) {
                onProgress?.invoke(
                    RuntimeInstallProgress(
                        currentPackage = pkg,
                        packageIndex = pkgNum,
                        totalPackages = packages.size,
                        stage = "جاري التحقق من سلامة ${pkg.zipName}...",
                        bytesDownloaded = zipFile.length(),
                        totalBytes = zipFile.length()
                    )
                )
                val actualHash = sha256(zipFile)
                check(actualHash.equals(expectedHash, ignoreCase = true)) {
                    "فشل التحقق من SHA-256 للملف ${pkg.zipName}. المتوقع: $expectedHash، الفعلي: $actualHash"
                }
            }

            onProgress?.invoke(
                RuntimeInstallProgress(
                    currentPackage = pkg,
                    packageIndex = pkgNum,
                    totalPackages = packages.size,
                    stage = "جاري فك ضغط ${pkg.displayName}...",
                    bytesDownloaded = zipFile.length(),
                    totalBytes = zipFile.length()
                )
            )

            val destDir = targetDir(pkg)
            if (destDir.exists()) {
                destDir.deleteRecursively()
            }
            destDir.mkdirs()

            extractZip(zipFile, destDir)

            if (pkg == RuntimePackage.JRE17) {
                makeExecutables(destDir)
            }

            if (zipFile.exists()) {
                zipFile.delete()
            }

            if (!isPackageInstalled(pkg)) {
                error("اكتمل فك ضغط ${pkg.zipName} ولكن لم يتم العثور على الملفات المتوقعة في ${destDir.absolutePath}")
            }
        }
    }

    private fun openConnectionWithRedirects(initialUrl: String): HttpURLConnection {
        var currentUrl = initialUrl
        var redirects = 0
        val maxRedirects = 8

        while (redirects <= maxRedirects) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                requestMethod = "GET"
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Mozilla/5.0 (Android; Mobile) SolimesLauncher")
                setRequestProperty("Accept", "*/*")
            }
            conn.connect()
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                check(!location.isNullOrBlank()) {
                    "إعادة توجيه بدون رابط Location من $currentUrl (رمز: $code)"
                }
                currentUrl = URL(URL(currentUrl), location).toString()
                redirects++
                continue
            }
            return conn
        }
        error("تجاوز الحد الأقصى لإعادة التوجيه للرابط: $initialUrl")
    }

    private fun downloadFile(
        urlStr: String,
        outFile: File,
        onChunk: (downloaded: Long, total: Long) -> Unit
    ) {
        val conn = openConnectionWithRedirects(urlStr)
        try {
            val responseCode = conn.responseCode
            check(responseCode in 200..299) {
                "فشل تحميل الملف من $urlStr (رمز الاستجابة: $responseCode)"
            }

            val totalBytes = conn.contentLengthLong
            var downloadedBytes = 0L

            BufferedInputStream(conn.inputStream).use { input ->
                FileOutputStream(outFile).use { output ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloadedBytes += read
                        onChunk(downloadedBytes, totalBytes)
                    }
                    output.flush()
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun extractZip(zipFile: File, destDir: File) {
        val canonicalDest = destDir.canonicalPath
        ZipInputStream(BufferedInputStream(zipFile.inputStream())).use { zipIn ->
            var entry = zipIn.nextEntry
            while (entry != null) {
                val outFile = File(destDir, entry.name)
                val canonicalOut = outFile.canonicalPath
                check(canonicalOut.startsWith("$canonicalDest${File.separator}") || canonicalOut == canonicalDest) {
                    "مسار غير آمن داخل ملف ZIP: ${entry.name}"
                }

                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val read = zipIn.read(buffer)
                            if (read == -1) break
                            fos.write(buffer, 0, read)
                        }
                        fos.flush()
                    }
                }
                zipIn.closeEntry()
                entry = zipIn.nextEntry
            }
        }
    }

    private fun makeExecutables(javaDir: File) {
        javaDir.walkTopDown().forEach { file ->
            if (file.isFile && (file.parentFile?.name == "bin" || file.name == "java")) {
                file.setExecutable(true, false)
            }
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        val hexChars = "0123456789abcdef"
        val bytes = digest.digest()
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            sb.append(hexChars[v ushr 4])
            sb.append(hexChars[v and 0x0f])
        }
        return sb.toString()
    }
}
