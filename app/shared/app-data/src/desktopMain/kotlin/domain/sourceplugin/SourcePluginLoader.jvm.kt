package com.wynime.app.domain.sourceplugin

import java.io.File
import java.net.URL
import java.net.URLClassLoader
import com.wynime.app.platform.Context
import com.wynime.source.plugin.api.SourcePluginEntryPoint
import com.wynime.source.plugin.api.SourcePluginContext
import com.wynime.utils.io.SystemPath
import com.wynime.utils.io.absolutePath

actual fun createSourcePluginLoader(context: Context): SourcePluginLoader = JvmSourcePluginLoader

/**
 * entryClass 本身（及其巢狀類別）優先從插件 artifact 載入，避免 host
 * classpath 上同名類別被 parent-first 委派頂替；其餘類別維持
 * parent-first，共享 host 的 plugin-api 與 runtime。
 */
private class EntryFirstClassLoader(
    urls: Array<URL>,
    parent: ClassLoader?,
    private val entryClass: String,
) : URLClassLoader(urls, parent) {
    override fun loadClass(name: String, resolve: Boolean): Class<*> {
        if (name == entryClass || name.startsWith("$entryClass\$")) {
            synchronized(getClassLoadingLock(name)) {
                findLoadedClass(name)?.let { loaded ->
                    if (resolve) resolveClass(loaded)
                    return loaded
                }
                try {
                    val loaded = findClass(name)
                    if (resolve) resolveClass(loaded)
                    return loaded
                } catch (e: ClassNotFoundException) {
                    // artifact 內沒有 entry class 時落回 parent-first，
                    // 之後的 classloader 檢查會拒絕非插件來源的 entry。
                }
            }
        }
        return super.loadClass(name, resolve)
    }
}

private object JvmSourcePluginLoader : SourcePluginLoader {
    override fun load(
        artifact: SystemPath,
        entryClass: String,
        context: SourcePluginContext,
    ): LoadedSourcePlugin {
        val artifactFile = File(artifact.absolutePath)
        check(artifactFile.isFile) { "Source plugin artifact does not exist: ${artifact.absolutePath}" }
        // 載入前設唯讀（與 Android 一致）；失敗即拒載，避免載入後被竄改。
        check(artifactFile.setWritable(false, false) && !artifactFile.canWrite()) {
            "Source plugin artifact must be read-only before class loading: ${artifact.absolutePath}"
        }
        val classLoader = EntryFirstClassLoader(
            arrayOf(artifactFile.toURI().toURL()),
            SourcePluginEntryPoint::class.java.classLoader,
            entryClass,
        )
        try {
            val entryPointClass = Class.forName(entryClass, true, classLoader)
            check(entryPointClass.classLoader === classLoader) {
                "Source plugin entry point $entryClass was not loaded from the plugin artifact"
            }
            val entryPoint = entryPointClass
                .getDeclaredConstructor()
                .apply { isAccessible = true }
                .newInstance() as? SourcePluginEntryPoint
                ?: error("$entryClass does not implement SourcePluginEntryPoint")
            return LoadedSourcePlugin(
                plugin = entryPoint.create(context),
                releaseClassLoader = { classLoader.close() },
            )
        } catch (e: Throwable) {
            classLoader.close()
            throw e
        }
    }
}
