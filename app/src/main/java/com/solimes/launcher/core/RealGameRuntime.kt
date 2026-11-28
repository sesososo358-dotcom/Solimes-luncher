package com.solimes.launcher.core.runtime

import android.content.Context
import java.io.File

/**
 * RealGameRuntime
 *
 * يوفّر مسارات بيئة التشغيل الحقيقية (Java 17 + natives + shims) لـ arm64-v8a،
 * ويبني متغيرات البيئة اللازمة لتشغيل اللعبة.
 *
 * الاعتماد الأساسي: RuntimeInstaller (هو المسؤول عن التنزيل/الفك/التحقق).
 * هذه الفئة للقراءة وبناء البيئة فقط، ولا تنزّل شيئًا بنفسها.
 */
class RealGameRuntime(
    private val context: Context,
    private val installer: RuntimeInstaller,
) {

    companion object {
        const val ABI = "arm64-v8a"

        const val ENV_JAVA_HOME = "JAVA_HOME"
        const val ENV_SOLIMES_JAVA_HOME = "SOLIMES_JAVA_HOME"
        const val ENV_SOLIMES_NATIVES_DIR = "SOLIMES_NATIVES_DIR"
        const val ENV_SOLIMES_SHIMS_DIR = "SOLIMES_SHIMS_DIR"
        const val ENV_LD_LIBRARY_PATH = "LD_LIBRARY_PATH"

        /** الحزمة الأساسية للجافا (بدلًا من JRE8). */
        val PRIMARY_JAVA_PACKAGE: RuntimePackage = RuntimePackage.JRE17
    }

    // ---------------------------------------------------------------------
    // المسارات
    // ---------------------------------------------------------------------

    private val runtimeRoot: File
        get() = File(context.filesDir, "runtime")

    /** files/runtime/java-17 */
    fun javaHome(): File = File(runtimeRoot, "java-17")

    /** files/runtime/java-17/bin/java */
    fun javaExecutable(): File = File(javaHome(), "bin/java")

    /** files/runtime/natives/arm64-v8a */
    fun nativesDir(): File = File(runtimeRoot, "natives/$ABI")

    /** files/runtime/shims */
    fun shimsDir(): File = File(runtimeRoot, "shims")

    // ---------------------------------------------------------------------
    // الحالة
    // ---------------------------------------------------------------------

    /** هل حزمة الجافا الأساسية مثبّتة وملف java قابل للتنفيذ؟ */
    fun isJavaReady(): Boolean =
        installer.isInstalled(PRIMARY_JAVA_PACKAGE) &&
            javaExecutable().let { it.isFile && it.canExecute() }

    fun isNativesReady(): Boolean =
        installer.isInstalled(RuntimePackage.NATIVES) && nativesDir().isDirectory

    fun isShimsReady(): Boolean =
        installer.isInstalled(RuntimePackage.SHIMS) && shimsDir().isDirectory

    fun isReady(): Boolean = isJavaReady() && isNativesReady() && isShimsReady()

    /** الحزم الناقصة، لتمريرها إلى RuntimeInstaller عند الحاجة. */
    fun missingPackages(): List<RuntimePackage> = buildList {
        if (!isJavaReady()) add(PRIMARY_JAVA_PACKAGE)
        if (!isNativesReady()) add(RuntimePackage.NATIVES)
        if (!isShimsReady()) add(RuntimePackage.SHIMS)
    }

    // ---------------------------------------------------------------------
    // متغيرات البيئة
    // ---------------------------------------------------------------------

    /**
     * يبني خريطة متغيرات البيئة لعملية اللعبة.
     *
     * @param base متغيرات البيئة الحالية (افتراضيًا System.getenv()).
     * @param extraLibraryDirs مجلدات مكتبات إضافية (مثلًا مجلد مكتبات GL/LWJGL
     *        الذي سيُربط لاحقًا) تُدمج في LD_LIBRARY_PATH بعد مسارات المشروع.
     * @param extraEnv متغيرات إضافية تُطبَّق في النهاية وتتغلب على ما سبق
     *        (باستثناء LD_LIBRARY_PATH الذي يبقى مدموجًا).
     */
    fun buildEnvironment(
        base: Map<String, String> = System.getenv(),
        extraLibraryDirs: List<File> = emptyList(),
        extraEnv: Map<String, String> = emptyMap(),
    ): MutableMap<String, String> {
        val env = LinkedHashMap<String, String>(base)

        val home = javaHome().absolutePath
        env[ENV_JAVA_HOME] = home
        env[ENV_SOLIMES_JAVA_HOME] = home
        env[ENV_SOLIMES_NATIVES_DIR] = nativesDir().absolutePath
        env[ENV_SOLIMES_SHIMS_DIR] = shimsDir().absolutePath

        env[ENV_LD_LIBRARY_PATH] = mergeLibraryPath(
            existing = base[ENV_LD_LIBRARY_PATH],
            dirs = projectLibraryDirs() + extraLibraryDirs.map { it.absolutePath },
        )

        extraEnv.forEach { (k, v) ->
            if (k != ENV_LD_LIBRARY_PATH) env[k] = v
        }
        return env
    }

    /** نسخة جاهزة لـ ProcessBuilder.environment(). */
    fun applyTo(builder: ProcessBuilder, extraLibraryDirs: List<File> = emptyList()) {
        val target = builder.environment()
        val built = buildEnvironment(base = target.toMap(), extraLibraryDirs = extraLibraryDirs)
        target.clear()
        target.putAll(built)
    }

    /** مسارات المكتبات الخاصة بالمشروع، بالترتيب: natives ثم shims ثم مكتبات JRE. */
    private fun projectLibraryDirs(): List<String> {
        val home = javaHome()
        return listOf(
            nativesDir(),
            shimsDir(),
            File(home, "lib"),
            File(home, "lib/server"),
            File(home, "lib/jli"),
        ).map { it.absolutePath }
    }

    /**
     * يدمج المسارات دون تكرار مع الحفاظ على الترتيب:
     * مسارات المشروع أولًا، ثم ما كان موجودًا مسبقًا في LD_LIBRARY_PATH.
     */
    private fun mergeLibraryPath(existing: String?, dirs: List<String>): String {
        val merged = LinkedHashSet<String>()
        dirs.forEach { d -> normalize(d)?.let(merged::add) }
        existing
            ?.split(':')
            ?.forEach { d -> normalize(d)?.let(merged::add) }
        return merged.joinToString(":")
    }

    private fun normalize(path: String): String? {
        val p = path.trim()
        if (p.isEmpty()) return null
        return if (p.length > 1) p.trimEnd('/') else p
    }
}
