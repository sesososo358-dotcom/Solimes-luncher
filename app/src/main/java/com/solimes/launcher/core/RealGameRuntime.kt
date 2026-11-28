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
        get() = if (bytesTotal > 0) (bytesDone.toFloat() /
