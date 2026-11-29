package com.solimes.launcher.core

import java.io.File

object RuntimeEnvironment {

    fun build(
        jreDir: File,
        nativesDir: File,
        shimsDir: File,
        workDir: File? = null,
        renderer: String = "gl4es"
    ): MutableMap<String, String> {
        val env = System.getenv().toMutableMap()

        val jreLibServer = File(jreDir, "lib/server").absolutePath
        val jreLib = File(jreDir, "lib").absolutePath
        val jreBin = File(jreDir, "bin").absolutePath

        val ldLibraryPath = listOf(
            nativesDir.absolutePath,
            shimsDir.absolutePath,
            jreLibServer,
            jreLib,
            env["LD_LIBRARY_PATH"]
        ).filter { !it.isNullOrBlank() }.joinToString(":")

        env["LD_LIBRARY_PATH"] = ldLibraryPath
        env["JAVA_HOME"] = jreDir.absolutePath
        env["PATH"] = listOfNotNull(jreBin, env["PATH"]).joinToString(":")

        if (workDir != null) {
            val tmpDir = File(workDir, "tmp").apply { mkdirs() }
            env["TMPDIR"] = tmpDir.absolutePath
        }

        // إعدادات الصوت عبر OpenAL
        val openAlFile = File(nativesDir, "libopenal.so")
        if (openAlFile.exists()) {
            env["ALSOFT_DRIVERS"] = "opensl"
        }

        // إعدادات محرك الرسم حسب الاختيار (الافتراضي gl4es)
        when (renderer.lowercase()) {
            "osmesa", "mesa" -> {
                env["LIBGL_DRIVERS_PATH"] = shimsDir.absolutePath
                env["MESA_GL_VERSION_OVERRIDE"] = "4.6"
                env["MESA_GLSL_VERSION_OVERRIDE"] = "460"
                env["GALLIUM_DRIVER"] = "llvmpipe"
                val osMesaFile = File(shimsDir, "libOSMesa.so")
                if (osMesaFile.exists()) {
                    env["LD_PRELOAD"] = osMesaFile.absolutePath
                }
            }

            "vulkan", "zink" -> {
                env["MESA_GL_VERSION_OVERRIDE"] = "4.6"
                env["MESA_GLSL_VERSION_OVERRIDE"] = "460"
                val vulkanFreedreno = File(shimsDir, "libvulkan_freedreno.so")
                if (vulkanFreedreno.exists()) {
                    env["VK_ICD_FILENAMES"] = vulkanFreedreno.absolutePath
                }
            }

            else -> {
                env["LIBGL_ES"] = "2"
                env["LIBGL_GL"] = "21"
                env["LIBGL_FB"] = "3"
                env["LIBGL_DRIVERS_PATH"] = shimsDir.absolutePath
                env["MESA_GL_VERSION_OVERRIDE"] = "4.6"
                env["MESA_GLSL_VERSION_OVERRIDE"] = "460"

                val gl4esFile = File(shimsDir, "libgl4es_114.so")
                if (gl4esFile.exists()) {
                    env["LD_PRELOAD"] = gl4esFile.absolutePath
                }
            }
        }

        return env
    }

    fun buildJavaLibraryPath(
        nativesDir: File,
        shimsDir: File,
        jreDir: File
    ): String {
        return listOf(
            nativesDir.absolutePath,
            shimsDir.absolutePath,
            File(jreDir, "lib/server").absolutePath,
            File(jreDir, "lib").absolutePath
        ).joinToString(":")
    }
}
