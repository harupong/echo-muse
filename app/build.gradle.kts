plugins {
    id("com.android.application")
}

// With `-PstockFireOs` the APK is for Amazon's own Fire OS 6. At every start that takes the microphone permission away from
// apps which are not Amazon's, but only where it is a runtime permission: it is not with a target below 23.
val forStockFireOs = providers.gradleProperty("stockFireOs").isPresent

val museGadgetSdkVersion = "v0.1.0-fork.2"

// The chibi-asr model (18 MB) is not in Git. With one of these files present it goes into the APK;
// without it the app builds as well and listens for "Hey Muse", except beside Alexa, where it is called by a Japanese name.
abstract class BundleWakeWordModelTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val candidates: ConfigurableFileCollection

    @get:Input
    abstract val required: Property<Boolean>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun bundle() {
        val target = outputDir.file("chibi-asr-int4.gguf").get().asFile
        target.delete()
        val model = candidates.files.firstOrNull { it.isFile }
        if (model != null) {
            model.copyTo(target)
        } else if (required.get()) {
            throw GradleException("chibi-asr-int4.gguf not found: put it in downloads/chibi-models")
        } else {
            logger.warn("chibi-asr-int4.gguf not found: building without the kana wake word")
        }
    }
}

val bundleWakeWordModel = tasks.register<BundleWakeWordModelTask>("bundleWakeWordModel") {
    required.set(forStockFireOs)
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
        // Fire OS 6, which the Echo Show 5 (2nd gen) ships with.
        minSdk = 25
        targetSdk = if (forStockFireOs) 22 else 34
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
        isCoreLibraryDesugaringEnabled = true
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

    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
