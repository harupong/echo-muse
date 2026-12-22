plugins {
    id("com.android.application")
}

val museGadgetSdkVersion = "v0.1.0-fork.1"

// The chibi-asr model (18 MB) is not in Git. With one of these files present it goes into the APK;
// without it the app builds as well and listens for "Hey Muse".
abstract class BundleWakeWordModelTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val candidates: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun bundle() {
        val target = outputDir.file("chibi-asr-int4.gguf").get().asFile
        target.delete()
        val model = candidates.files.firstOrNull { it.isFile }
        if (model != null) {
            model.copyTo(target)
        } else {
            logger.warn("chibi-asr-int4.gguf not found: building without the kana wake word")
        }
    }
}

val bundleWakeWordModel = tasks.register<BundleWakeWordModelTask>("bundleWakeWordModel") {
    candidates.from(
        rootProject.file("downloads/chibi-bench/models/chibi-asr-int4.gguf"),
        rootProject.file("downloads/chibi-models/chibi-asr-int4.gguf"),
    )
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(bundleWakeWordModel, BundleWakeWordModelTask::outputDir)
    }
}

android {
    namespace = "jp.nuits.echomuse"
    compileSdk = 35

    defaultConfig {
        applicationId = "jp.nuits.echomuse"
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "MUSE_GADGET_SDK_VERSION", "\"$museGadgetSdkVersion\"")

        ndk {
            // libchibi_wakeword.so is built for cronos only: an arm64 device would load no library for it.
            abiFilters += "armeabi-v7a"
        }
    }

    androidResources {
        // Stored as is, so that its size is known without reading it.
        noCompress += "gguf"
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.github.harupong.muse-gadget-android:media-rtc:$museGadgetSdkVersion")
    implementation("com.github.harupong.muse-gadget-android:wakeword:$museGadgetSdkVersion")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
