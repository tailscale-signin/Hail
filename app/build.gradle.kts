plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

android {
    val signingProps = file("../signing.properties")
    val localPreview = providers.gradleProperty("localPreview").map(String::toBoolean).getOrElse(false)
    val modern = localPreview || providers.gradleProperty("modernLibraries").orNull.toBoolean()
    sourceSets.getByName("main").kotlin.directories.add(if (modern) "src/modern/kotlin" else "src/legacy/kotlin")
    val officialRelease = providers.gradleProperty("officialRelease").map(String::toBoolean).getOrElse(false)
    // A local source archive has no Git metadata. Keep its diagnostics distinct from a release.
    val hasGit = rootProject.file(".git").exists()
    val commitHash = if (!hasGit) "local" else providers.exec {
        workingDir = rootDir
        commandLine = "git rev-parse --short HEAD".split(" ")
    }.standardOutput.asText.get().trim()
    val fullCommitHash = if (!hasGit) "local-source" else providers.exec {
        workingDir = rootDir
        commandLine = listOf("git", "rev-parse", "HEAD")
    }.standardOutput.asText.get().trim()
    val commitSubject = if (!hasGit) "" else providers.exec {
        workingDir = rootDir
        commandLine = "git log -1 --pretty=%s".split(" ")
    }.standardOutput.asText.get().trim()

    namespace = "com.aistra.hail"
    if (modern) {
        buildToolsVersion = "37.0.0"
    }
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.aistra.hail"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        minSdk = if (modern) 24 else 23
        targetSdk = 37
        versionCode = 74
        versionName = "1.13.37"
        buildConfigField("String", "GIT_COMMIT_SHA", "\"$fullCommitHash\"")
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = if (hasGit) "-g$commitHash" else "-local"
            // Opt-in non-debuggable build for local use, isolated from the installed release.
            if (localPreview) {
                versionNameSuffix = "-preview-$commitHash-r3"
                isDebuggable = false
                isMinifyEnabled = true
                isShrinkResources = true
                proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (!officialRelease && !commitSubject.startsWith("[release]")) versionNameSuffix = "-g$commitHash"
            signingConfig = if (signingProps.exists()) {
                val props = `java.util`.Properties().apply { load(signingProps.reader()) }
                signingConfigs.create("release") {
                    storeFile = file(props.getProperty("storeFile"))
                    storePassword = props.getProperty("storePassword")
                    keyAlias = props.getProperty("keyAlias")
                    keyPassword = props.getProperty("keyPassword")
                }
            } else null
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro"
            )
        }
    }
    androidResources {
        generateLocaleConfig = true
        // Do not compress the dex files, so the apk can be imported as a privileged app
        noCompress += "dex"
    }
    compileOptions {
        // Shizuku's listener APIs use Java collection methods unavailable on API 23.
        isCoreLibraryDesugaringEnabled = true
    }
    buildFeatures {
        aidl = true
        viewBinding = true
        buildConfig = true
        compose = true
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}
androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            output.outputFileName.set(output.versionName.map { "Hail-v${it}.apk" })
        }
    }
}
java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}
kotlin {
    jvmToolchain(21)
}

apply(from = rootProject.file("gradle/preview-constraints.gradle.kts"))

dependencies {
    implementation(project(":firewall"))
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.ui.tooling.preview)
    debugImplementation(libs.androidx.ui.tooling)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.livedata.ktx)
    implementation(libs.androidx.navigation.fragment.ktx)
    implementation(libs.androidx.navigation.ui.ktx)
    implementation(libs.androidx.preference.ktx)
    implementation(libs.androidx.swiperefreshlayout)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.pinyin4j)
    implementation(libs.material)
    implementation(libs.insetter)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.dhizuku.api)
    implementation(libs.appiconloader)
    implementation(libs.compose.preference)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.hiddenapibypass)
    compileOnly(libs.libxposed.api)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.uiautomator)
}

// Keep runtime and instrumentation requirements separate. The BOM version alone
// cannot establish an AAR's minimum Android version.
tasks.register("writeDependencyQualificationInventory") {
    group = "verification"
    description = "Record resolved runtime and test artifacts for the API 23 compatibility audit"
    doLast {
        val report = layout.buildDirectory.file("reports/hail/dependency-inventory.tsv").get().asFile
        report.parentFile.mkdirs()
        val rows = listOf("releaseRuntimeClasspath", "debugAndroidTestRuntimeClasspath").flatMap { name ->
            // Project components expose several AGP secondary artifacts. Their manifests
            // are checked by the normal build; inspect published dependency AARs here.
            configurations.getByName(name).incoming.artifactView {
                componentFilter { it is org.gradle.api.artifacts.component.ModuleComponentIdentifier }
            }.artifacts.artifacts.map { artifact ->
                listOf(name, artifact.id.componentIdentifier.displayName, artifact.file.extension, artifact.file.absolutePath)
                    .joinToString("\t")
            }
        }
        report.writeText("configuration\tcoordinate\ttype\tpath\n" + rows.sorted().joinToString("\n") + "\n")
    }
}
