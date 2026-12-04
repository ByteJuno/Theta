package io.github.bytejuno.thetacore.plugin

import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import javax.tools.ToolProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies the 4-step open delegation order in [PluginClassLoader] (docs/DESIGN.md §4):
 * 1. Boot / platform classes (e.g. java.*, javax.net.ssl.*, org.xml.*)
 * 2. SHARED_PACKAGES -> host classloader first
 * 3. Plugin's own classes/third-party libraries -> plugin DEX/JAR first (e.g. bundled OkHttp)
 * 4. Fallback to host classloader -> opens host/core internal classes to advanced plugins
 */
class PluginClassLoaderTest {
    private fun compile(sources: Map<String, String>, outputDir: File, classpath: List<File> = emptyList()) {
        val compiler = checkNotNull(ToolProvider.getSystemJavaCompiler()) { "JDK compiler unavailable" }
        val srcRoot = Files.createTempDirectory("theta-cl-src").toFile()
        try {
            val files = sources.map { (rel, content) ->
                File(srcRoot, rel).apply {
                    parentFile.mkdirs()
                    writeText(content)
                }
            }
            outputDir.mkdirs()
            val args = mutableListOf("-d", outputDir.absolutePath)
            if (classpath.isNotEmpty()) {
                args += listOf("-cp", classpath.joinToString(File.pathSeparator) { it.absolutePath })
            }
            args += files.map { it.absolutePath }
            val exit = compiler.run(null, null, null, *args.toTypedArray())
            assertEquals("javac failed for $sources", 0, exit)
        } finally {
            srcRoot.deleteRecursively()
        }
    }

    @Test fun fourStepDelegationOpensHostInternalsWhilePreservingBootSharedAndBundledLibs() {
        val root = Files.createTempDirectory("theta-open-cl").toFile()
        try {
            val hostClasses = File(root, "host-classes")
            val pluginClasses = File(root, "plugin-classes")

            // Host provides: a SHARED_PACKAGES class, a third-party class (okhttp3), and a host internal class.
            compile(
                mapOf(
                    "io/github/bytejuno/thetacore/sdk/SharedSdkContract.java" to """
                        package io.github.bytejuno.thetacore.sdk;
                        public final class SharedSdkContract {
                            public static String origin() { return "host-sdk"; }
                        }
                    """.trimIndent(),
                    "okhttp3/BundledHttpClient.java" to """
                        package okhttp3;
                        public final class BundledHttpClient {
                            public static String version() { return "host-okhttp"; }
                        }
                    """.trimIndent(),
                    "io/github/bytejuno/thetacore/internal/HostInternalService.java" to """
                        package io.github.bytejuno.thetacore.internal;
                        public final class HostInternalService {
                            public static String secret() { return "host-internal-ok"; }
                        }
                    """.trimIndent(),
                ),
                hostClasses,
            )

            // Plugin bundles: a conflicting SHARED_PACKAGES copy (must lose to host),
            // its own okhttp3 copy (must win over host), and an entry class referencing all 4 tiers.
            compile(
                mapOf(
                    "io/github/bytejuno/thetacore/sdk/SharedSdkContract.java" to """
                        package io.github.bytejuno.thetacore.sdk;
                        public final class SharedSdkContract {
                            public static String origin() { return "plugin-sdk-shadow"; }
                        }
                    """.trimIndent(),
                    "okhttp3/BundledHttpClient.java" to """
                        package okhttp3;
                        public final class BundledHttpClient {
                            public static String version() { return "plugin-okhttp"; }
                        }
                    """.trimIndent(),
                    "demo/OpenPluginSample.java" to """
                        package demo;
                        import io.github.bytejuno.thetacore.internal.HostInternalService;
                        import io.github.bytejuno.thetacore.sdk.SharedSdkContract;
                        import javax.net.ssl.SSLSocketFactory;
                        import okhttp3.BundledHttpClient;
                        import org.xml.sax.Attributes;
                        public final class OpenPluginSample {
                            public String inspect() {
                                return SSLSocketFactory.class.getName() + "|"
                                    + Attributes.class.getName() + "|"
                                    + SharedSdkContract.origin() + "|"
                                    + BundledHttpClient.version() + "|"
                                    + HostInternalService.secret();
                            }
                            public Class<?> bundledClientClass() { return BundledHttpClient.class; }
                            public Class<?> hostInternalClass() { return HostInternalService.class; }
                            public Class<?> sharedSdkClass() { return SharedSdkContract.class; }
                        }
                    """.trimIndent(),
                ),
                pluginClasses,
                classpath = listOf(hostClasses),
            )

            val boot = Any::class.java.classLoader
            val hostLoader = URLClassLoader(arrayOf(hostClasses.toURI().toURL()), boot)
            val pluginLoader = object : URLClassLoader(
                arrayOf(pluginClasses.toURI().toURL()),
                HostClassFilter(hostLoader, boot),
            ) {
                override fun loadClass(name: String, resolve: Boolean): Class<*> {
                    findLoadedClass(name)?.let { return it }
                    return resolvePluginClass(
                        name = name,
                        resolve = resolve,
                        loadViaParentAndSelf = { className, shouldResolve -> super.loadClass(className, shouldResolve) },
                        loadFromHost = hostLoader::loadClass,
                    )
                }
            }

            try {
                val sampleClass = pluginLoader.loadClass("demo.OpenPluginSample")
                assertSame(pluginLoader, sampleClass.classLoader)
                val instance = sampleClass.getDeclaredConstructor().newInstance()

                val summary = sampleClass.getMethod("inspect").invoke(instance) as String
                assertEquals(
                    "javax.net.ssl.SSLSocketFactory|org.xml.sax.Attributes|host-sdk|plugin-okhttp|host-internal-ok",
                    summary,
                )

                val sharedClass = sampleClass.getMethod("sharedSdkClass").invoke(instance) as Class<*>
                val bundledClass = sampleClass.getMethod("bundledClientClass").invoke(instance) as Class<*>
                val internalClass = sampleClass.getMethod("hostInternalClass").invoke(instance) as Class<*>

                // Step 2: SHARED_PACKAGES comes from host.
                assertSame(hostLoader, sharedClass.classLoader)
                // Step 3: Plugin-bundled OkHttp comes from pluginLoader (takes precedence over host).
                assertSame(pluginLoader, bundledClass.classLoader)
                // Step 4: Host internal class falls back to hostLoader.
                assertSame(hostLoader, internalClass.classLoader)

                // Missing classes still fail with ClassNotFoundException.
                assertThrows(ClassNotFoundException::class.java) {
                    pluginLoader.loadClass("com.nonexistent.MissingPluginClass")
                }
                assertTrue("androidx.compose." in SHARED_PACKAGES)
                assertTrue("io.github.bytejuno.thetacore.sdk." in SHARED_PACKAGES)
                assertTrue("kotlin." in SHARED_PACKAGES)
                assertTrue("kotlinx.coroutines." in SHARED_PACKAGES)
                assertTrue("kotlinx.serialization." in SHARED_PACKAGES)
            } finally {
                pluginLoader.close()
                hostLoader.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
