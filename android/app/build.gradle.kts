plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

val repositoryRoot: File = rootProject.projectDir.parentFile

// The save engine is the desktop program's own package: the copy in this
// project (see tools/sync_engine.py) goes into the app unchanged.
val engineDir = layout.buildDirectory.dir("engine-python").get().asFile
val syncEngine = tasks.register<Sync>("syncEngine") {
    from(File(repositoryRoot, "luvbox")) {
        include("*.py")
        // Desktop screens; nothing the phone runs imports them.
        exclude("qt_*.py")
        into("luvbox")
    }
    into(engineDir)
}

// One place decides library versions: the lock file, kept the same as the desktop program's.
fun pinned(name: String): String {
    val line = File(repositoryRoot, "requirements-lock.txt").readLines()
        .map { it.trim() }
        .firstOrNull { it.lowercase().replace('_', '-').startsWith("$name==") }
        ?: error("$name is not pinned in requirements-lock.txt")
    return "$name==${line.substringAfter("==")}"
}

// The app's own version, apart from the desktop program's. The number Android
// compares on an update is derived from it (UpdateRules.code does the same).
val appVersion: String = File(rootProject.projectDir, "version.txt").readText().trim()
val appVersionParts: List<Int> = appVersion.split(".").map { it.toInt() }
require(appVersionParts.size == 3 && appVersionParts[1] < 100 && appVersionParts[2] < 100) {
    "version.txt must hold a version like 1.2.3"
}

android {
    namespace = "app.luvbox"
    // The GIF converter ships as a native library and is run as a program, which
    // Android allows only from the folder native libraries are unpacked to.
    packaging { jniLibs { useLegacyPackaging = true } }
    compileSdk = 36

    defaultConfig {
        applicationId = "app.luvbox"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionParts[0] * 10000 + appVersionParts[1] * 100 + appVersionParts[2]
        versionName = appVersion
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    buildTypes {
        // Built unsigned: android/release.ps1 signs it with the key kept in the
        // Windows account, which Gradle itself cannot reach.
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = null
        }
    }
}

chaquopy {
    defaultConfig {
        version = "3.12"
        buildPython(File(repositoryRoot, ".venv/Scripts/python.exe").absolutePath)
        pip {
            for (name in listOf("gallery-dl", "requests", "urllib3", "idna", "charset-normalizer", "certifi")) {
                install(pinned(name))
            }
        }
    }
    sourceSets {
        getByName("main") {
            srcDir(engineDir)
        }
    }
}

tasks.configureEach {
    if (name.contains("PythonSources")) dependsOn(syncEngine)
}

// The notice the app shows: our list of components, then each license text.
abstract class NoticeTask : DefaultTask() {
    @get:InputFiles abstract val parts: ConfigurableFileCollection
    @get:Input abstract val titles: ListProperty<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun write() {
        val files = parts.files.toList()
        val names = titles.get()
        require(files.size == names.size) { "Every license text needs a title." }
        val text = files.mapIndexed { index, file ->
            (if (names[index].isEmpty()) "" else "\n\n==== " + names[index] + " ====\n\n") +
                file.readText().replace("\r\n", "\n").trim('\n')
        }.joinToString("") + "\n"
        File(outputDir.get().asFile, "open-source-notices.txt").writeText(text)
    }
}

val noticeParts: List<Pair<String, File>> = listOf(
    "" to File(projectDir.parentFile, "licenses/NOTICE.txt"),
    "LuvBox and gallery-dl: GNU General Public License, version 2" to File(repositoryRoot, "LICENSE"),
    "FFmpeg: GNU Lesser General Public License, version 2.1" to File(repositoryRoot, "tools/ffmpeg/LICENSE.LGPLv2.1.txt"),
    "Python" to File(projectDir.parentFile, "licenses/Python-LICENSE.txt"),
    "bzip2" to File(projectDir.parentFile, "licenses/bzip2-LICENSE.txt"),
    "XZ Utils" to File(projectDir.parentFile, "licenses/xz-COPYING.0BSD.txt"),
    "libffi" to File(projectDir.parentFile, "licenses/libffi-LICENSE.txt"),
    "Expat" to File(projectDir.parentFile, "licenses/expat-COPYING.txt"),
    "libmpdec" to File(projectDir.parentFile, "licenses/libmpdec-LICENSE.txt"),
    "Chaquopy: MIT License" to File(projectDir.parentFile, "licenses/Chaquopy-LICENSE.txt"),
    "Requests, and OpenSSL, Android Jetpack and Kotlin: Apache License 2.0" to File(projectDir.parentFile, "licenses/requests-LICENSE.txt"),
    "Requests: notice" to File(projectDir.parentFile, "licenses/requests-NOTICE.txt"),
    "Pretendard: SIL Open Font License, version 1.1" to File(projectDir.parentFile, "licenses/Pretendard-OFL.txt"),
    "urllib3" to File(projectDir.parentFile, "licenses/urllib3-LICENSE.txt"),
    "idna" to File(projectDir.parentFile, "licenses/idna-LICENSE.md"),
    "charset-normalizer" to File(projectDir.parentFile, "licenses/charset-normalizer-LICENSE.txt"),
    "certifi" to File(projectDir.parentFile, "licenses/certifi-LICENSE.txt"),
)
val buildNotice = tasks.register<NoticeTask>("buildNotice") {
    parts.from(noticeParts.map { it.second })
    titles.set(noticeParts.map { it.first })
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(buildNotice) { it.outputDir }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.core:core-ktx:1.15.0")
    testImplementation("junit:junit:4.13.2")
}
