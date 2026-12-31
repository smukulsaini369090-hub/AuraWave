import org.gradle.process.ExecOperations
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.library)
}

// Embedded SoundBrain C++20 64-bit psychoacoustic mastering engine + BSD pffft.
// Mirrors :opusDecoder's cacheable CMake build so CI/local builds reuse stripped 16 KB-aligned .so libs.
val dspNdkVersion = libs.versions.androidNdk.get()
val dspCmakeVersion = "4.1.2"
val dspAbis = listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")

android {
    namespace = "com.aurawave.dsp"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    lint {
        ignoreTestSources = true
    }
}

@CacheableTask
abstract class BuildDspEngineJni
    @Inject
    constructor(
        private val exec: ExecOperations,
        private val fs: FileSystemOperations,
    ) : DefaultTask() {
        @get:InputFiles
        @get:PathSensitive(PathSensitivity.RELATIVE)
        @get:IgnoreEmptyDirectories
        abstract val cppSources: ConfigurableFileCollection

        @get:Input
        abstract val ndkVersion: Property<String>

        @get:Input
        abstract val cmakeVersion: Property<String>

        @get:Input
        abstract val abis: ListProperty<String>

        @get:Input
        abstract val minSdk: Property<Int>

        @get:Internal
        abstract val cppDirectory: DirectoryProperty

        @get:Internal
        abstract val sdkDirectory: DirectoryProperty

        @get:Internal
        abstract val workDirectory: DirectoryProperty

        @get:OutputDirectory
        abstract val outputDirectory: DirectoryProperty

        @TaskAction
        fun build() {
            val sdk = sdkDirectory.get().asFile
            val ndk = sdk.resolve("ndk/${ndkVersion.get()}")
            val cmakeBin = sdk.resolve("cmake/${cmakeVersion.get()}/bin")
            val executableSuffix = if (System.getProperty("os.name").startsWith("Windows")) ".exe" else ""
            if (!ndk.isDirectory || !cmakeBin.isDirectory) {
                error("Missing NDK ${ndkVersion.get()} or CMake ${cmakeVersion.get()} in ${sdk.absolutePath}")
            }

            fs.delete { delete(outputDirectory) }
            for (abi in abis.get()) {
                val buildDir = workDirectory.get().asFile.resolve(abi)
                fs.delete { delete(buildDir) }
                exec.exec {
                    commandLine(
                        cmakeBin.resolve("cmake$executableSuffix"),
                        "-S",
                        cppDirectory.get().asFile,
                        "-B",
                        buildDir,
                        "-G",
                        "Ninja",
                        "-DCMAKE_MAKE_PROGRAM=${cmakeBin.resolve("ninja$executableSuffix")}",
                        "-DCMAKE_TOOLCHAIN_FILE=${ndk.resolve("build/cmake/android.toolchain.cmake")}",
                        "-DANDROID_ABI=$abi",
                        "-DANDROID_PLATFORM=android-${minSdk.get()}",
                        "-DANDROID_STL=c++_static",
                        "-DCMAKE_BUILD_TYPE=Release",
                    )
                }
                exec.exec {
                    commandLine(
                        cmakeBin.resolve("cmake$executableSuffix"),
                        "--build",
                        buildDir,
                        "--target",
                        "aurawave_dsp",
                    )
                }
                fs.copy {
                    from(buildDir.resolve("libaurawave_dsp.so"))
                    into(outputDirectory.get().asFile.resolve(abi))
                }
            }
        }
    }

val buildDspEngineJni =
    tasks.register<BuildDspEngineJni>("buildDspEngineJni") {
        cppDirectory.set(layout.projectDirectory.dir("src/main/cpp"))
        cppSources.from(
            fileTree("src/main/cpp") {
                exclude("**/.git", "**/.git/**")
            },
        )
        ndkVersion.set(dspNdkVersion)
        cmakeVersion.set(dspCmakeVersion)
        abis.set(dspAbis)
        minSdk.set(24)
        sdkDirectory.set(androidComponents.sdkComponents.sdkDirectory)
        workDirectory.set(layout.buildDirectory.dir("dsp-cmake"))
        outputDirectory.set(layout.buildDirectory.dir("dsp-jniLibs"))
    }

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildDspEngineJni, BuildDspEngineJni::outputDirectory)
    }
}

dependencies {
    implementation(libs.androidx.annotation)
    compileOnly(libs.kotlin.annotations.jvm)
    testImplementation(libs.junit4)
}
