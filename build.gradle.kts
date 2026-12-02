import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations

plugins {
    kotlin("jvm") version "2.3.21"
    kotlin("plugin.compose") version "2.3.21"
    id("org.jetbrains.compose") version "1.7.3"
}

group = "com.brief"
version = "1.0.0"

kotlin {
    jvmToolchain(21)
}

repositories {
    google()
    mavenCentral()
    maven("https://maven.pkg.jetbrains.space/public/p/compose/dev")
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.0")
    implementation("com.google.code.gson:gson:2.10.1")
}

// ---------------------------------------------------------------------------
// Python engine (PyInstaller) build automation
//
// The desktop app shells out to a standalone `bridge` binary produced by
// PyInstaller from python_engine/bridge.py. In development the venv + bridge.py
// are used directly, but packaged distributions must ship the binary inside
// the app resources. These tasks make that automatic and incremental:
//
//   setupPythonEngineVenv -> venv + python_engine dependencies (once)
//   buildPythonEngine     -> PyInstaller bundle (only when sources change)
//   copyPythonEngine      -> dist/bridge into the Compose Desktop app resources
//
// Any package*/createDistributable task therefore produces a DMG/MSI/Deb that
// includes the Python engine. Opt out with: -Pbrief.skipPythonEngine=true
//
// The build runs on macOS, Windows, and Linux. MLX dependencies are pinned to
// Apple Silicon via environment markers in python_engine/requirements.txt,
// so the venv (and the PyInstaller bundle built from it) automatically
// excludes MLX on non-Mac platforms. Bridge spec handles missing MLX.
// ---------------------------------------------------------------------------

val pythonEngineDir = project.file("python_engine")
val venvDirFile = project.file("venv")
val hostOs = org.gradle.internal.os.OperatingSystem.current()
val venvPythonFile = venvDirFile.resolve(if (hostOs.isWindows) "Scripts/python.exe" else "bin/python")

// Python launcher selection. The engine's native dependencies (PyAV,
// CTranslate2, MLX) lag behind brand-new CPython releases: on a bleeding-edge
// interpreter pip falls back to source builds that need pkg-config/CMake and
// often fail. So prefer known-good versions, newest first, and only fall back
// to whatever `python`/`py` is on the PATH.
val pythonLauncherCandidates: List<List<String>> = if (hostOs.isWindows) {
    listOf(listOf("py", "-3.13"), listOf("py", "-3.12"), listOf("py", "-3.11"), listOf("python"))
} else {
    listOf("python3.13", "python3.12", "python3.11").map { listOf(it) } + listOf(listOf("python3"))
}

fun probeLauncher(cmd: List<String>): String? = try {
    val proc = Runtime.getRuntime().exec((cmd + "--version").toTypedArray())
    val output = proc.inputStream.readBytes().decodeToString() + proc.errorStream.readBytes().decodeToString()
    proc.waitFor()
    Regex("Python (\\d+\\.\\d+)").find(output)?.groupValues?.get(1)
} catch (e: Exception) {
    null
}

// First candidate that responds, newest supported Python first.
val pythonLauncherCmd: List<String> =
    pythonLauncherCandidates.firstOrNull { probeLauncher(it) != null } ?: pythonLauncherCandidates.last()
val pythonLauncherVersionStr: String? = probeLauncher(pythonLauncherCmd)

// The venv records its interpreter version in pyvenv.cfg ("version = 3.12.16").
fun venvCfgVersion(venvDir: File): String? {
    val cfg = venvDir.resolve("pyvenv.cfg")
    if (!cfg.exists()) return null
    return cfg.readLines().firstOrNull { it.startsWith("version =") }
        ?.removePrefix("version =")?.trim()?.substringBeforeLast(".")
}

// A venv can exist with the right interpreter yet be empty: pip installs all
// requirements in one transaction, and if any package fails to build (e.g.
// llama-cpp-python with no compiler) NOTHING gets installed. Probe key imports
// so such a venv is detected and re-provisioned instead of producing cryptic
// ModuleNotFoundError crashes at transcription time.
fun venvHasEngineDeps(): Boolean = try {
    val proc = ProcessBuilder(venvPythonFile.absolutePath, "-c", "import requests, faster_whisper")
        .redirectErrorStream(true)
        .start()
    proc.inputStream.readBytes()
    proc.waitFor() == 0
} catch (e: Exception) {
    false
}

val skipPythonEngine = providers.gradleProperty("brief.skipPythonEngine").orNull?.toBoolean() ?: false
val pythonEngineEnabled = !skipPythonEngine

// Compose Desktop copies <appResourcesRootDir>/<os>-<arch> into the packaged app.
val hostResourcesDirName = run {
    val os = org.gradle.internal.os.OperatingSystem.current()
    val arch = System.getProperty("os.arch").lowercase()
    val osName = when {
        os.isMacOsX -> "macos"
        os.isWindows -> "windows"
        os.isLinux -> "linux"
        else -> error("Unsupported host OS: ${os.name}")
    }
    "$osName-" + if (arch.contains("aarch64") || arch.contains("arm")) "arm64" else "x64"
}

abstract class SetupPythonEngineVenvTask @Inject constructor(
    private val execOps: ExecOperations
) : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    val requirementsFile: RegularFileProperty = project.objects.fileProperty()

    @get:Input
    val pythonLauncher: ListProperty<String> = project.objects.listProperty(String::class.java)

    @get:Internal
    val venvDir: RegularFileProperty = project.objects.fileProperty()

    @get:Internal
    val venvPython: RegularFileProperty = project.objects.fileProperty()

    @get:OutputFile
    val stampFile: RegularFileProperty = project.objects.fileProperty()

    private fun venvInterpreterVersion(): String? {
        val cfg = venvDir.get().asFile.resolve("pyvenv.cfg")
        if (!cfg.exists()) return null
        return cfg.readLines().firstOrNull { it.startsWith("version =") }
            ?.removePrefix("version =")?.trim()?.substringBeforeLast(".")
    }

    private fun launcherVersion(): String? {
        val out = ByteArrayOutputStream()
        return try {
            execOps.exec {
                commandLine(pythonLauncher.get() + listOf("--version"))
                standardOutput = out
            }
            Regex("Python (\\d+\\.\\d+)").find(out.toString("UTF-8"))?.groupValues?.get(1)
        } catch (e: Exception) {
            null
        }
    }

    @TaskAction
    fun prepare() {
        // A venv is rebuilt when its interpreter is gone (e.g. Homebrew removed
        // the Python it was created from, leaving broken symlinks) or when the
        // selected launcher's version differs from the one the venv was built
        // with (site-packages are version-specific). Re-running `venv` on top
        // of a broken venv does NOT repair its symlinks, so wipe it entirely.
        val interpreterAvailable = runCatching {
            venvPython.get().asFile.toPath().toRealPath().toFile().exists()
        }.getOrDefault(false)
        val launcherVer = launcherVersion()
        val venvVer = venvInterpreterVersion()
        val versionMismatch = launcherVer != null && venvVer != null && launcherVer != venvVer
        if (!interpreterAvailable || versionMismatch) {
            project.delete(venvDir.get().asFile)
            execOps.exec {
                commandLine(pythonLauncher.get() + listOf("-m", "venv", venvDir.get().asFile.absolutePath))
            }
        }
        execOps.exec {
            commandLine(
                venvPython.get().asFile.absolutePath, "-m", "pip", "install",
                "-r", requirementsFile.get().asFile.absolutePath
            )
        }
        stampFile.get().asFile.writeText("venv prepared for Brief python engine")
    }
}

abstract class BuildPythonEngineTask @Inject constructor(
    private val execOps: ExecOperations
) : DefaultTask() {

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val sources: ConfigurableFileCollection = project.objects.fileCollection()

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    val requirementsFile: RegularFileProperty = project.objects.fileProperty()

    @get:Internal
    val venvPython: RegularFileProperty = project.objects.fileProperty()

    @get:Internal
    val engineDir: RegularFileProperty = project.objects.fileProperty()

    @get:OutputDirectory
    val distDir: RegularFileProperty = project.objects.fileProperty()

    @TaskAction
    fun build() {
        val dir = engineDir.get().asFile
        execOps.exec {
            workingDir(dir)
            commandLine(
                venvPython.get().asFile.absolutePath, "-m", "PyInstaller",
                "bridge.spec",
                "--noconfirm",
                "--distpath", dir.resolve("dist").absolutePath,
                "--workpath", dir.resolve("build/pyinstaller").absolutePath
            )
        }
    }
}

val setupPythonEngineVenv = tasks.register<SetupPythonEngineVenvTask>("setupPythonEngineVenv") {
    group = "build"
    description = "Ensures the Python venv exists with the python_engine dependencies installed."
    onlyIf("can be skipped with -Pbrief.skipPythonEngine=true") { pythonEngineEnabled }
    pythonLauncher.set(pythonLauncherCmd)
    requirementsFile.set(pythonEngineDir.resolve("requirements.txt"))
    venvDir.set(venvDirFile)
    venvPython.set(venvPythonFile)
    stampFile.set(venvDirFile.resolve(".brief-venv-setup.stamp"))
    // Self-heal: rebuild when the venv interpreter is gone (broken symlinks),
    // was created from a different Python than the selected launcher, or is
    // missing its dependencies (half-destroyed by a failed pip transaction).
    outputs.upToDateWhen {
        runCatching { venvPythonFile.toPath().toRealPath() }.isSuccess &&
            venvCfgVersion(venvDirFile) == pythonLauncherVersionStr &&
            venvHasEngineDeps()
    }
}

val buildPythonEngine = tasks.register<BuildPythonEngineTask>("buildPythonEngine") {
    group = "build"
    description = "Builds the standalone Python engine binary with PyInstaller."
    dependsOn(setupPythonEngineVenv)
    onlyIf("can be skipped with -Pbrief.skipPythonEngine=true") { pythonEngineEnabled }
    sources.from(fileTree(pythonEngineDir) { include("*.py", "*.spec") })
    requirementsFile.set(pythonEngineDir.resolve("requirements.txt"))
    venvPython.set(venvPythonFile)
    engineDir.set(pythonEngineDir)
    distDir.set(pythonEngineDir.resolve("dist/bridge"))
}

// --- Copy PyInstaller bridge binary into Compose Desktop app resources ---
val copyPythonEngine = tasks.register<Copy>("copyPythonEngine") {
    group = "build"
    description = "Copies the PyInstaller bridge binary into the Compose Desktop app resources."
    dependsOn(buildPythonEngine)
    onlyIf("the PyInstaller output exists (can be skipped with -Pbrief.skipPythonEngine=true)") {
        !skipPythonEngine && pythonEngineDir.resolve("dist/bridge").exists()
    }
    from(pythonEngineDir.resolve("dist/bridge"))
    into(layout.buildDirectory.dir("appResources/$hostResourcesDirName/python_engine"))
    // Gradle's Copy does not reliably preserve the PyInstaller binary's exec bit
    filePermissions { unix("rwxr-xr-x") } // 0755
}

// Ensure the copy runs before any packaging or distribution task.
// prepareAppResources is included because Compose consumes the appResources
// directory from it (required by Gradle's implicit-dependency validation);
// the python build chain is incremental, so `run` stays fast after the first build.
tasks.matching {
    it.name.startsWith("package") ||
    it.name.contains("Distributable") ||
    it.name == "prepareAppResources"
}.configureEach {
    dependsOn(copyPythonEngine)
}

compose.desktop {
    application {
        mainClass = "brief.MainKt"
        nativeDistributions {
            targetFormats(
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Dmg,
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Msi,
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Deb
            )
            packageName = "Brief"
            macOS {
                bundleID = "com.brief.app"
                iconFile.set(project.file("src/main/resources/logo.icns"))
            }
            appResourcesRootDir.set(layout.buildDirectory.dir("appResources"))

            buildTypes.release.proguard {
                isEnabled.set(false)
            }

            jvmArgs("--enable-native-access=ALL-UNNAMED")
        }
    }
}
