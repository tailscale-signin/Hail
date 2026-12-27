import javax.inject.Inject
import java.util.zip.GZIPInputStream
import java.security.MessageDigest
import org.gradle.api.file.ArchiveOperations
import org.gradle.api.file.FileSystemOperations
import org.gradle.process.ExecOperations

plugins { id("com.android.library") }

android {
    namespace = "com.aistra.hail.firewall"
    if (providers.gradleProperty("localPreview").orNull.toBoolean() ||
        providers.gradleProperty("modernLibraries").orNull.toBoolean()) {
        buildToolsVersion = "37.0.0"
    }
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        // Normal builds support API 23. Firewall entry points are disabled below API 30.
        minSdk = if (providers.gradleProperty("localPreview").orNull.toBoolean() ||
            providers.gradleProperty("modernLibraries").orNull.toBoolean()) 24 else 23
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
        buildConfigField("String", "APPLICATION_ID", "\"com.aistra.hail\"")
    }
    buildTypes {
        debug { buildConfigField("String", "APPLICATION_ID", "\"com.aistra.hail.debug\"") }
    }
    buildFeatures { aidl = true; viewBinding = true; buildConfig = true }
    compileOptions { isCoreLibraryDesugaringEnabled = true }
}
java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }
kotlin { jvmToolchain(21) }

apply(from = rootProject.file("gradle/preview-constraints.gradle.kts"))

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.cardview)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.shizuku.api)
    // Already used by the host's Shizuku package manager. Only fixed read-only
    // connectivity getters are invoked by the firewall compatibility reader.
    implementation(libs.hiddenapibypass)
    implementation(libs.shizuku.provider)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.json)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

abstract class CompileDaemonDexTask : DefaultTask() {
    @get:InputFile
    abstract val javaSource: RegularFileProperty

    @get:Internal
    abstract val sdkDirectory: DirectoryProperty

    @get:Input
    abstract val buildToolsVersion: Property<String>

    @get:Input
    abstract val compileSdkVersion: Property<String>

    @get:Input
    abstract val minApi: Property<Int>

    @get:Internal
    abstract val workDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val execOps: ExecOperations

    @get:Inject
    abstract val fsOps: FileSystemOperations

    @get:Inject
    abstract val archiveOps: ArchiveOperations

    @TaskAction
    fun compile() {
        val sdk = sdkDirectory.get().asFile
        val d8 = File(sdk, "build-tools/${buildToolsVersion.get()}/lib/d8.jar")
        val bin = File(System.getProperty("java.home"), "bin")
        val javac = File(bin, if (File.separatorChar == '\\') "javac.exe" else "javac")
        require(javac.isFile) { "Use a full JDK to build Hail. Missing $javac" }
        val androidJar = File(sdk, "platforms/android-${compileSdkVersion.get()}/android.jar")
        require(d8.exists()) { "d8 not found at $d8 (install the matching build-tools)" }
        require(androidJar.exists()) { "android.jar not found at $androidJar" }

        val work = workDir.get().asFile
        fsOps.delete { delete(work) }
        val classesDir = File(work, "classes").apply { mkdirs() }

        execOps.exec {
            commandLine(
                javac.absolutePath, "--release", "11",
                "-d", classesDir.absolutePath,
                "-classpath", androidJar.absolutePath,
                javaSource.get().asFile.absolutePath
            )
        }

        val classFiles = classesDir.walkTopDown()
            .filter { it.isFile && it.extension == "class" }
            .map { it.absolutePath }
            .toList()
        require(classFiles.isNotEmpty()) { "javac produced no .class files for the daemon" }

        val dexZip = File(work, "daemon.zip")
        // The SDK shell wrapper is d8.bat on Windows. Run the same SDK entry point on every OS.
        execOps.javaexec {
            classpath(d8)
            mainClass.set("com.android.tools.r8.D8")
            args("--min-api", minApi.get().toString(), "--output", dexZip.absolutePath,
                "--lib", androidJar.absolutePath)
            args(classFiles)
        }

        val out = outputDir.get().asFile
        fsOps.delete { delete(out) }
        out.mkdirs()
        fsOps.copy {
            from(archiveOps.zipTree(dexZip)) {
                include("classes.dex")
                rename("classes.dex", "daemon.bin")
            }
            into(out)
        }
    }
}

val compileDaemonDex = tasks.register<CompileDaemonDexTask>("compileDaemonDex") {
    javaSource.set(layout.projectDirectory.file("src/main/java/com/aistra/hail/firewall/daemon/SystemDaemon.java"))
    sdkDirectory.set(androidComponents.sdkComponents.sdkDirectory)
    buildToolsVersion.set(provider { android.buildToolsVersion })
    compileSdkVersion.set("37.2")
    minApi.set(30)
    workDir.set(layout.buildDirectory.dir("intermediates/daemonDex"))
}
abstract class ExpandBundledFontTask : DefaultTask() {
    @get:InputFile abstract val compressedFont: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @TaskAction fun expand() {
        val bytes = GZIPInputStream(compressedFont.get().asFile.inputStream()).use { it.readBytes() }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        check(bytes.size == 11727056 && digest == "b7d1d16fed94c9704432772df79b54492e15f77e65c3173322af8c088e5125e9") {
            "Bundled upstream font checksum mismatch"
        }
        val destination = outputDir.file("font/hail_fw_ndot.ttf").get().asFile
        destination.parentFile.mkdirs()
        destination.writeBytes(bytes)
    }
}
val expandBundledFont = tasks.register<ExpandBundledFontTask>("expandBundledFont") {
    compressedFont.set(layout.projectDirectory.file("src/main/font-source/ndot.ttf.gz"))
    outputDir.set(layout.buildDirectory.dir("generated/firewallFontRes"))
}
androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(compileDaemonDex, CompileDaemonDexTask::outputDir)
        variant.sources.res?.addGeneratedSourceDirectory(expandBundledFont, ExpandBundledFontTask::outputDir)
    }
}
