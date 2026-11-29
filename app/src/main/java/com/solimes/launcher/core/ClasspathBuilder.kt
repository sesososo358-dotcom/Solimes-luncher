package com.solimes.launcher.core

import java.io.File

object ClasspathBuilder {

    fun build(vararg jarDirs: File): String {
        val jars = linkedSetOf<String>()
        for (dir in jarDirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            dir.walkTopDown()
                .filter { it.isFile && it.extension.equals("jar", ignoreCase = true) }
                .map { it.absolutePath }
                .sorted()
                .forEach { jars.add(it) }
        }
        return jars.joinToString(separator = ":")
    }
}
