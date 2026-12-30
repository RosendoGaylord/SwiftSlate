import java.io.File
import java.net.URI
import java.security.MessageDigest
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val baseVersion = "1.0"

android {
    namespace = "com.musheer360.swiftslate"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.musheer360.swiftslate"
        minSdk = 26
        targetSdk = 36
        versionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
        versionName = (project.findProperty("versionName") as String?) ?: "$baseVersion-dev"

        // Ship exactly the locales that exist in res/, and nothing else.
        //
        // Derived from the directory listing on purpose. The previous hand-written
        // `resourceConfigurations` allow-list of 7 locales silently discarded the 43
        // translations contributed in #104 — they sat in the repo, were kept green by CI lint,
        // and never reached a single user, while issue #100 was answered with "Done — Italian
        // added". Deriving the list means a new values-<locale>/ ships the moment it lands, so
        // that failure mode cannot come back.
        //
        // The filter is still worth having: without it AndroidX/Compose contributes its own
        // strings for ~30 further locales that SwiftSlate does not translate, for ~64KB of APK
        // in languages the app cannot actually speak.
        //
        // Deliberately NOT translated (removed in this commit): bn, gu, kn, ml, mr, pa, ta, te,
        // ur, fil. English is an official language in India, Pakistan and the Philippines and is
        // the default for technology there, so native-language phone UI is the exception rather
        // than the norm — especially among users who sideload an APK and paste an API key from
        // an English-only provider console. Hindi is kept as the one Indian language with broad
        // native-UI adoption. Re-add a directory and it ships automatically.
        val locales = file("src/main/res").listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("values-") && it.name != "values-night" }
            .map { it.name.removePrefix("values-") }
        androidResources.localeFilters += (listOf("en") + locales)
    }

    androidResources {
        // Generates <locale-config> from the locales in res/ and references it from the
        // manifest, which is what lets Android 13+ users pick a per-app language in
        // Settings > Apps > SwiftSlate > Language. Without it a heavily localized app is
        // still stuck following the system language.
        generateLocaleConfig = true
    }

    signingConfigs {
        val ksFile = System.getenv("KEYSTORE_FILE")
        val ksPassword = System.getenv("KEYSTORE_PASSWORD")
        val ksAlias = System.getenv("KEY_ALIAS")
        val ksKeyPassword = System.getenv("KEY_PASSWORD")
        if (ksFile != null && ksPassword != null && ksAlias != null && ksKeyPassword != null) {
            create("release") {
                storeFile = file(ksFile)
                storePassword = ksPassword
                keyAlias = ksAlias
                keyPassword = ksKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
                "proguard-release.pro"
            )
        }
        // Installable side by side with a stable release: a different applicationId means
        // Android treats it as a separate app, so testing a pull request never touches the
        // installed stable build, its API keys, its commands or its accessibility setting.
        //
        // Shrunk and non-debuggable like release (a debuggable accessibility service is not
        // something to hand out), but signed with the local debug key so pull requests from
        // forks can build it without access to the release signing secrets.
        //
        // The label and icon are overridden in src/preview/res so the two are told apart on
        // the launcher and in Settings > Accessibility.
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
            signingConfig = signingConfigs.getByName("debug")
            setProguardFiles(
                listOf(
                    getDefaultProguardFile("proguard-android-optimize.txt"),
                    "proguard-rules.pro"
                )
            )
            matchingFallbacks += listOf("release")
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
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/DEPENDENCIES",
                "/META-INF/INDEX.LIST",
                "/META-INF/*.kotlin_module",
                "/META-INF/versions/**",
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json",
                "kotlin/**",
                "META-INF/com.android.tools/**"
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("io.coil-kt:coil-svg:2.7.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.work:work-runtime:2.12.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("androidx.test:core-ktx:1.7.0")
}

// Pinned open-source OCR models, fetched at build time, verified as Git blob objects,
// and bundled in the APK. No user screenshots or runtime model downloads are involved.
abstract class PrepareOcrModels : DefaultTask() {
    @get:Input
    val revision = "88169441a5a6de8aa40939d709b3db1ab4270774"
    private val models = mapOf(
        "eng.traineddata" to Pair(4113088, "bbef4675053b5b468cdb477053e28b1c698ba08e"),
        "ben.traineddata" to Pair(855841, "7e9054d1de309714009a85555f5276168d41af9c"),
        "hin.traineddata" to Pair(1122751, "a8f0aaec09378115b12a2c6287c57695d082aea2"),
        "LICENSE" to Pair(11358, "d645695673349e3947e8e5ae42332d0ac3164cd7")
    )
    @get:Input
    val modelManifest: Map<String, String> = models.mapValues { it.value.first.toString() + ":" + it.value.second }

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun prepare() {
        val folder = outputDirectory.get().asFile.resolve("tessdata")
        check(folder.isDirectory || folder.mkdirs())
        for ((name, spec) in models) {
            val file = folder.resolve(name)
            fun verified(candidate: File): Boolean {
                if (!candidate.isFile || candidate.length() != spec.first.toLong()) return false
                val md = MessageDigest.getInstance("SHA-1")
                md.update(("blob " + candidate.length() + "\u0000").toByteArray(Charsets.UTF_8))
                candidate.inputStream().use { input ->
                    val bytes = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(bytes)
                        if (count < 0) break
                        md.update(bytes, 0, count)
                    }
                }
                return md.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) } == spec.second
            }
            if (verified(file)) continue
            val tmp = folder.resolve(name + ".part")
            val connection = URI("https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/" + revision + "/" + name)
                .toURL().openConnection().apply {
                    connectTimeout = 30_000
                    readTimeout = 60_000
                }
            try {
                connection.getInputStream().use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                check(verified(tmp)) { "OCR asset verification failed: " + name }
                if (file.exists()) check(file.delete())
                check(tmp.renameTo(file))
            } finally { if (tmp.exists()) tmp.delete() }
        }
    }
}

// Wire each variant's generated assets through the supported Android Gradle Plugin API.
// AGP supplies the output directory and schedules this task before merging assets.
androidComponents {
    onVariants { variant ->
        val task = tasks.register<PrepareOcrModels>(
            "prepare" + variant.name.replaceFirstChar { it.uppercaseChar() } + "OcrModels"
        )
        variant.sources.assets?.addGeneratedSourceDirectory(task, PrepareOcrModels::outputDirectory)
    }
}
