package io.github.bytejuno.thetacore.plugin

import dalvik.system.DexClassLoader
import java.io.File

/**
 * 宿主优先共享包。平台类不在这里，它们走 boot 加载器。
 *
 * 和 `proguard-rules.pro`、Gradle 插件的排除列表保持同步。
 */
internal val SHARED_PACKAGES = listOf(
    "androidx.collection.",
    "androidx.compose.",
    "androidx.lifecycle.",
    "androidx.savedstate.",
    "io.github.bytejuno.thetacore.sdk.",
    "kotlin.",
    "kotlinx.coroutines.",
    "kotlinx.serialization.",
)

/**
 * 插件类加载器的父加载器：
 * 1. Android boot / 平台类优先交由 boot 加载器解析；
 * 2. [SHARED_PACKAGES] 优先交由宿主类加载器解析；
 * 3. 其余类先抛出 [ClassNotFoundException]，让插件自己的 DEX 优先解析（避免自带第三方库如 OkHttp 与宿主冲突）。
 */
internal class HostClassFilter(
    private val host: ClassLoader,
    boot: ClassLoader? = Any::class.java.classLoader,
) : ClassLoader(boot) {
    override fun findClass(name: String): Class<*> {
        if (SHARED_PACKAGES.any(name::startsWith)) return host.loadClass(name)
        throw ClassNotFoundException(name)
    }
}

/**
 * 开放式 4 步解析顺序（docs/DESIGN.md §4）：
 * 1. boot / 平台类
 * 2. [SHARED_PACKAGES] -> host
 * 3. 插件自身 DEX（由 [loadViaParentAndSelf] 执行 1-3）
 * 4. 回退到 [loadFromHost]（开放宿主与内核内部类）
 */
internal fun resolvePluginClass(
    name: String,
    resolve: Boolean,
    loadViaParentAndSelf: (String, Boolean) -> Class<*>,
    loadFromHost: (String) -> Class<*>,
): Class<*> = try {
    loadViaParentAndSelf(name, resolve)
} catch (_: ClassNotFoundException) {
    loadFromHost(name)
}

/**
 * 开放式插件类加载器（docs/DESIGN.md §4）：
 * 继承 [DexClassLoader] 使插件内定义类的 defining ClassLoader 为本实例，从而保证插件字节码中的符号引用
 * 同样遵循 4 步委派：boot 平台类 -> 宿主共享包 -> 插件自带 DEX -> 回退宿主内部类。
 */
private class OpenPluginClassLoader(
    apkPath: String,
    private val host: ClassLoader,
) : DexClassLoader(apkPath, null, null, HostClassFilter(host)) {
    override fun loadClass(name: String, resolve: Boolean): Class<*> {
        findLoadedClass(name)?.let { return it }
        return resolvePluginClass(
            name = name,
            resolve = resolve,
            loadViaParentAndSelf = { className, shouldResolve -> super.loadClass(className, shouldResolve) },
            loadFromHost = host::loadClass,
        )
    }
}

internal fun createPluginClassLoader(apk: File, host: ClassLoader): ClassLoader =
    OpenPluginClassLoader(apk.path, host)
