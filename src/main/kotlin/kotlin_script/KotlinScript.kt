@file:OptIn(org.jetbrains.kotlin.buildtools.api.ExperimentalBuildToolsApi::class)

package kotlin_script

import com.github.ajalt.mordant.terminal.Terminal
import java.io.IOException
import java.net.URLClassLoader
import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.util.jar.Attributes
import java.util.jar.Manifest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import kotlin.io.path.*
import kotlin.system.exitProcess
import org.jetbrains.kotlin.buildtools.api.BaseCompilationOperation
import org.jetbrains.kotlin.buildtools.api.CompilationResult
import org.jetbrains.kotlin.buildtools.api.KotlinLogger
import org.jetbrains.kotlin.buildtools.api.KotlinToolchains
import org.jetbrains.kotlin.buildtools.api.SharedApiClassesClassLoader
import org.jetbrains.kotlin.buildtools.api.arguments.CommonCompilerArguments
import org.jetbrains.kotlin.buildtools.api.arguments.CompilerPlugin
import org.jetbrains.kotlin.buildtools.api.arguments.JvmCompilerArguments
import org.jetbrains.kotlin.buildtools.api.arguments.enums.JvmTarget
import org.jetbrains.kotlin.buildtools.api.jvm.JvmPlatformToolchain
import org.jetbrains.kotlin.buildtools.api.jvm.operations.JvmCompilationOperation

class KotlinScript(
    private val mavenRepoUrl: String = System.getenv("M2_CENTRAL_REPO")
        ?.takeIf { v -> v.isNotBlank() }
        ?.trim()
        ?: "https://repo1.maven.org/maven2",
    private val mavenRepoCache: Path? = System.getenv("M2_LOCAL_MIRROR")
        ?.takeIf { v -> v.isNotBlank() }
        ?.trim()
        ?.let { Paths.get(it) },
    private val localRepo: Path = System.getenv("M2_LOCAL_REPO")
        ?.takeIf { v -> v.isNotBlank() }
        ?.trim()
        ?.let { Paths.get(it) }
        ?: userHome.resolve(".m2/repository"),
    private val progress: Boolean = false,
    private val trace: Boolean = false,
    private val force: Boolean = false,
) {
    private val javaVersion =
        System.getProperty("java.vm.specification.version") ?: "1.8"

    private val kotlinJvmTarget = when (javaVersion) {
        in supportedJavaVersions -> javaVersion
        else -> supportedJavaVersions.last()
    }

    private val p = Progress(
        t = Terminal(),
        trace = trace,
        stdErrIsTerm = progress
    )

    private val resolver = Resolver(
        mavenRepoUrl = mavenRepoUrl,
        mavenRepoCache = mavenRepoCache,
        localRepo = localRepo,
        p = p
    )

    private fun defaultDependencyVersion(d: Dependency): String {
        return when (d.groupId) {
            KOTLIN_GROUP_ID -> KOTLIN_VERSION
            else -> error("no default version for $d")
        }
    }

    private val kotlinJvmTargetEnum: JvmTarget by lazy {
        JvmTarget.entries.firstOrNull { t -> t.stringValue == kotlinJvmTarget }
            ?: error("unsupported jvm target: $kotlinJvmTarget")
    }

    private fun compileInProcess(
        compilerDependencies: List<Path>,
        compilerPlugins: List<Pair<String, Path>>,
        compileClassPath: List<Path>,
        sources: List<Path>,
        destination: Path,
        compilerLog: StringBuilder
    ): CompilationResult {
        var result: Result<CompilationResult>? = null
        val compilerThread = thread(name = "kotlin_script-compiler") {
            result = runCatching {
                compileInProcessImpl(
                    compilerDependencies,
                    compilerPlugins,
                    compileClassPath,
                    sources,
                    destination,
                    compilerLog
                )
            }
        }
        compilerThread.join()
        return result?.getOrThrow()
            ?: error("compiler thread terminated without a result")
    }

    private fun compileInProcessImpl(
        compilerDependencies: List<Path>,
        compilerPlugins: List<Pair<String, Path>>,
        compileClassPath: List<Path>,
        sources: List<Path>,
        destination: Path,
        compilerLog: StringBuilder
    ): CompilationResult {
        val classLoader = URLClassLoader(
            compilerDependencies.map { f -> f.toUri().toURL() }.toTypedArray(),
            SharedApiClassesClassLoader()
        )
        val contextClassLoader = Thread.currentThread().contextClassLoader
        try {
            val toolchains = KotlinToolchains.loadImplementation(classLoader)
            val jvmToolchain = toolchains.getToolchain(
                JvmPlatformToolchain::class.java
            )
            val builder = jvmToolchain.jvmCompilationOperationBuilder(
                sources,
                destination
            )
            builder.compilerArguments.apply {
                this[JvmCompilerArguments.CLASSPATH] = compileClassPath
                this[JvmCompilerArguments.JVM_TARGET] = kotlinJvmTargetEnum
                this[JvmCompilerArguments.NO_STDLIB] = true
                this[JvmCompilerArguments.NO_REFLECT] = true
                if (compilerPlugins.isNotEmpty()) {
                    this[CommonCompilerArguments.COMPILER_PLUGINS] =
                        compilerPlugins.map { (id, path) ->
                            CompilerPlugin(
                                pluginId = id,
                                classpath = listOf(path),
                                rawArguments = emptyList(),
                                orderingRequirements = emptySet()
                            )
                        }
                }
            }
            builder[BaseCompilationOperation.COMPILER_ARGUMENTS_LOG_LEVEL] =
                when {
                    trace ->
                        JvmCompilationOperation.CompilerArgumentsLogLevel.DEBUG
                    else ->
                        JvmCompilationOperation.CompilerArgumentsLogLevel.ERROR
                }
            val operation = builder.build()
            toolchains.createBuildSession().use { session ->
                return session.executeOperation(
                    operation,
                    toolchains.createInProcessExecutionPolicy(),
                    CompilerLogger(compilerLog, trace)
                )
            }
        } finally {
            Thread.currentThread().contextClassLoader = contextClassLoader
            classLoader.close()
        }
    }

    private class CompilerLogger(
        private val compilerLog: StringBuilder,
        private val debugEnabled: Boolean
    ) : KotlinLogger {
        override val isDebugEnabled: Boolean get() = debugEnabled

        private fun append(prefix: Char, msg: String, throwable: Throwable?) {
            compilerLog.append(prefix).append(": ").append(msg).append('\n')
            throwable?.let { compilerLog.append(it.stackTraceToString()) }
        }

        override fun error(msg: String, throwable: Throwable?) =
            append('e', msg, throwable)

        override fun warn(msg: String, throwable: Throwable?) =
            append('w', msg, throwable)

        override fun info(msg: String) = append('i', msg, null)

        override fun debug(msg: String) {
            if (debugEnabled) {
                append('d', msg, null)
            }
        }

        override fun lifecycle(msg: String) = append('l', msg, null)
    }

    private fun ZipOutputStream.writeFileTree(start: Path) {
        val startFullPath = start.toUri().path
        Files.walkFileTree(start, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes) =
                FileVisitResult.CONTINUE.also {
                    val fullPath = dir.toUri().path
                    val entryName = fullPath.removePrefix(startFullPath)
                    if (entryName.isNotEmpty()) {
                        putNextEntry(ZipEntry(entryName))
                        closeEntry()
                    }
                }
            override fun visitFile(file: Path, attrs: BasicFileAttributes) =
                FileVisitResult.CONTINUE.also {
                    val fullPath = file.toUri().path
                    val entryName = fullPath.removePrefix(startFullPath)
                    if (entryName.isNotEmpty()) {
                        putNextEntry(ZipEntry(entryName))
                        file.inputStream().use { `in` ->
                            `in`.copyTo(this@writeFileTree)
                        }
                        closeEntry()
                    }
                }
        })
    }

    fun jarCachePath(metaData: MetaData): Path =
        localRepo / metaData.jarCachePath(kotlinJvmTarget)

    fun compile(script: Script): MetaData {
        val addClassPath = listOf(kotlinStdlibDependency)
        val metaData = parseMetaData(KOTLIN_SCRIPT_VERSION, script).let { md ->
            md.copy(dep = addClassPath + md.dep.map { d ->
                if (d.version.isBlank()) {
                    d.copy(version = defaultDependencyVersion(d))
                } else {
                    d
                }
            })
        }

        val compilerDependencies = mutableMapOf<Dependency, Path>()
        val resolvedDependencies = mutableMapOf<Dependency, Path>()

        val targetFile = jarCachePath(metaData)
        if (!force && targetFile.isReadable()) {
            // only need to fetch runtime dependencies
            resolver.resolveLibs(
                emptyList(),
                metaData.dep
                    .filterNot { d -> d.scope == Scope.Plugin }
                    .map { d ->
                        if (d.version.isBlank()) {
                            d.copy(version = defaultDependencyVersion(d))
                        } else {
                            d
                        }
                    },
                compilerDependencies,
                resolvedDependencies
            )
            return metaData
        }

        // copy script to temp dir
        val tmp = createTempDirectory(script.path.name)
        Runtime.getRuntime().addShutdownHook(thread(start = false) {
            cleanup(tmp)
        })
        val maxDepth = metaData.inc.maxOfOrNull { inc ->
            // e.g. ../../../common/util.kt -> 2
            inc.path.indexOfLast { component -> component.name == ".." }
        } ?: -1
        val scriptTmpSubPath = when {
            maxDepth >= 0 -> {
                // e.g. maxDepth = 2
                // /work/kotlin_script/src/main/kotlin/main.kt
                // -> src/main/kotlin/main.kt
                val nameCount = script.path.nameCount
                val scriptSubPath = script.path.subpath(
                    nameCount - maxDepth - 2,
                    nameCount
                )
                scriptSubPath
            }

            else -> script.path.fileName
        }
        val scriptTmpPath = tmp / scriptTmpSubPath
        val scriptTmpParent = scriptTmpPath.parent
        val incFiles = p.withProgress("initializing $tmp") {
            if (tmp != scriptTmpParent && !scriptTmpParent.exists()) {
                scriptTmpParent.createDirectories()
            }
            scriptTmpPath.outputStream().use { out ->
                out.write(metaData.mainScript.data)
            }

            // copy inc to temp dir
            metaData.inc.map { inc ->
                val tmpIncFile = scriptTmpParent / inc.path
                val tmpIncParent = tmpIncFile.parent
                if (tmp != tmpIncParent) {
                    tmpIncParent.createDirectories()
                }
                tmpIncFile.outputStream().use { out ->
                    out.write(inc.data)
                }
                tmpIncFile
            }
        }

        val sources = (listOf(scriptTmpPath) + incFiles).filter { f ->
            when (f.extension) {
                "kt", "kts" -> true
                else -> false
            }
        }
        if (sources.isNotEmpty()) {
            p.trace(
                "compiling",
                sources.joinToString(" ") { f -> f.absolutePathString() }
            )
        }

        resolver.resolveLibs(
            if (sources.isEmpty()) emptyList() else compilerClassPath,
            metaData.dep.map { d ->
                if (d.version.isBlank()) {
                    d.copy(version = defaultDependencyVersion(d))
                } else {
                    d
                }
            },
            compilerDependencies,
            resolvedDependencies
        )
        val compilerLog = StringBuilder()
        val compilationResult = if (sources.isEmpty()) {
            CompilationResult.COMPILATION_SUCCESS
        } else {
            p.withProgress(
                "compiling ${scriptTmpPath.fileName}"
            ) {
                compileInProcess(
                    compilerDependencies.map { (_, f) -> f.toAbsolutePath() },
                    resolvedDependencies
                        .filter { (d, _) -> d.scope == Scope.Plugin }
                        .map { (d, f) ->
                            "${d.groupId}:${d.artifactId}" to f.toAbsolutePath()
                        },
                    resolvedDependencies
                        .filter { (d, _) -> d.scope == Scope.Compile }
                        .map { (_, f) -> f.toAbsolutePath() },
                    sources,
                    tmp,
                    compilerLog
                )
            }
        }

        if (compilationResult != CompilationResult.COMPILATION_SUCCESS) {
            System.err.println(compilerLog)
            exitProcess(1)
        }

        System.gc()

        // embed metadata into jar
        p.trace("write", (tmp / "kotlin_script.metadata").absolutePathString())
        metaData.storeToFile(tmp / "kotlin_script.metadata")
        val manifestFile = tmp.resolve(MANIFEST_PATH)
        val manifest = when {
            manifestFile.exists() ->
                manifestFile.inputStream().use { `in` ->
                    Manifest(`in`)
                }
            else -> Manifest()
        }
        manifest.mainAttributes.apply {
            Attributes.Name.MANIFEST_VERSION.let { key ->
                if (!contains(key)) put(key, "1.0")
            }
        }
        manifestFile.parent?.createDirectories()
        manifestFile.outputStream().use { out ->
            manifest.write(out)
        }

        targetFile.parent?.createDirectories()
        val permissions = PosixFilePermissions.asFileAttribute(
            setOf(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE
            )
        )
        try {
            Files.createFile(targetFile, permissions)
        } catch (_: UnsupportedOperationException) {
        } catch (_: java.nio.file.FileAlreadyExistsException) {
            targetFile.setPosixFilePermissions(permissions.value())
        }
        p.trace("write", targetFile.absolutePathString())
        targetFile.outputStream().use { out ->
            ZipOutputStream(out).use { zout ->
                zout.writeFileTree(tmp)
                zout.finish()
            }
        }

        cleanup(tmp)

        return metaData
    }

    companion object {
        private const val KOTLIN_VERSION = "2.5.0"
        private const val KOTLIN_GROUP_ID = "org.jetbrains.kotlin"

        private const val KOTLIN_SCRIPT_VERSION = "$KOTLIN_VERSION.36"

        private val kotlinStdlibDependency = Dependency(
            groupId = KOTLIN_GROUP_ID,
            artifactId = "kotlin-stdlib",
            version = KOTLIN_VERSION,
            sha256 = "6163cdd7e635d01bf9f0329f9b4e7f67bb46454497c235e82d129fee470183a7",
            size = 1906666
        )

        private val compilerClassPath = listOf(
            // BEGIN_COMPILER_CLASS_PATH
            kotlinStdlibDependency,
            Dependency(
                groupId = KOTLIN_GROUP_ID,
                artifactId = "kotlin-build-tools-compat",
                version = KOTLIN_VERSION,
                sha256 = "f3e8c33ac2f9233e73ea6ced12ef883c20b43bf24a498f654ec82d2d6b7cf38f",
                size = 172621
            ),
            Dependency(
                groupId = KOTLIN_GROUP_ID,
                artifactId = "kotlin-build-tools-impl",
                version = KOTLIN_VERSION,
                sha256 = "8cc03d8c0021b0794f5b8f4d383081bb9f9a8b0b9b7cdd5de9430a822de4317e",
                size = 6968393
            ),
            Dependency(
                groupId = KOTLIN_GROUP_ID,
                artifactId = "typescript-export-standalone-embeddable",
                version = KOTLIN_VERSION,
                sha256 = "89bd2639ee7dd85727fad2bdab007ef201ee39ea5444580d66e9fc8c941c8633",
                size = 11378167
            ),
            Dependency(
                groupId = KOTLIN_GROUP_ID,
                artifactId = "kotlin-compiler-runner",
                version = KOTLIN_VERSION,
                sha256 = "03d19c51a40df983c363a19184c176c46159f85b38d80f6158bbaf6eb280e6fa",
                size = 20340
            ),
            Dependency(
                groupId = KOTLIN_GROUP_ID,
                artifactId = "kotlin-compiler-embeddable",
                version = KOTLIN_VERSION,
                sha256 = "16f389272d6bfd2a02dde9b2f5b99048de8a55ffa03877accb45ec46fba15b81",
                size = 59197151
            ),
            Dependency(
                groupId = "org.jetbrains.kotlin",
                artifactId = "kotlin-reflect",
                version = "1.6.10",
                sha256 = "3277ac102ae17aad10a55abec75ff5696c8d109790396434b496e75087854203",
                size = 3038560
            ),
            Dependency(
                groupId = KOTLIN_GROUP_ID,
                artifactId = "kotlin-build-tools-cri-impl",
                version = KOTLIN_VERSION,
                sha256 = "50ad893a619caccd92f06694a07b71ad0b792bfbcf8ef5e0639bc5d96e3391b7",
                size = 577539
            ),
            Dependency(
                groupId = KOTLIN_GROUP_ID,
                artifactId = "kotlin-daemon-client",
                version = KOTLIN_VERSION,
                sha256 = "08e9ecbf0a46fd02a8e6936d63ec07dead9603c516fbf3658a207e8626666e47",
                size = 249707
            ),
            Dependency(
                groupId = "org.jetbrains",
                artifactId = "annotations",
                version = "13.0",
                sha256 = "ace2a10dc8e2d5fd34925ecac03e4988b2c0f851650c94b8cef49ba1bd111478",
                size = 17536
            ),
            Dependency(
                groupId = KOTLIN_GROUP_ID,
                artifactId = "kotlin-tooling-core",
                version = KOTLIN_VERSION,
                sha256 = "4dc5ec54a924c0d66d6f918e67aa28a569275a64cdfdaab11061c9eb9bb16b67",
                size = 89529
            ),
            Dependency(
                groupId = "org.jetbrains.kotlinx",
                artifactId = "kotlinx-coroutines-core-jvm",
                version = "1.8.0",
                sha256 = "9860906a1937490bf5f3b06d2f0e10ef451e65b95b269f22daf68a3d1f5065c5",
                size = 1548360
            ),
            Dependency(
                groupId = KOTLIN_GROUP_ID,
                artifactId = "kotlin-daemon-embeddable",
                version = KOTLIN_VERSION,
                sha256 = "68e7b6065b9270e64143b73156898182f9c167c4922ad921d5c1791872a52f8d",
                size = 372674
            ),
            Dependency(
                groupId = KOTLIN_GROUP_ID,
                artifactId = "kotlin-build-tools-api",
                version = KOTLIN_VERSION,
                sha256 = "68077e48da6fe8ebcaf03371eb7e0b0103e75256e8a37f57b60fd8e48d3e6b7a",
                size = 575956
            ),
            // END_COMPILER_CLASS_PATH
        )

        private val userHome = Paths.get(System.getProperty("user.home")
            ?: error("user.home system property not set"))

        private val supportedJavaVersions = listOf(
            "1.8",
            *(9 .. 28).map(Int::toString).toTypedArray()
        )

        private const val MANIFEST_PATH = "META-INF/MANIFEST.MF"

        private fun cleanup(dir: Path) {
            if (!dir.exists()) {
                return
            }
            try {
                Files.walkFileTree(dir, object : SimpleFileVisitor<Path>() {
                    override fun postVisitDirectory(dir: Path, exc: IOException?) =
                            FileVisitResult.CONTINUE.also { Files.delete(dir) }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes) =
                            FileVisitResult.CONTINUE.also { Files.delete(file) }
                })
            } catch (ex: Throwable) {
                System.err.println("warning: exception on cleanup: $ex")
            }
        }

        @JvmStatic
        @JvmName("compileScript")
        internal fun compileScript(
            scriptFile: Path,
            scriptData: ByteArray,
            scriptFileSha256: String,
            scriptMetadata: Path
        ): Path {
            val flags = System.getProperty("kotlin_script.flags") ?: ""
            val script = Script(scriptFile, "sha256=$scriptFileSha256", scriptData)
            val kotlinScript = KotlinScript(
                progress = "-P" in flags,
                trace = "-x" in flags,
                force = "-f" in flags,
            )
            val metaData = kotlinScript.compile(script)
            metaData.storeToFile(scriptMetadata)
            return kotlinScript.jarCachePath(metaData)
        }

    }
}
