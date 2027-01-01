plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.conecode.cloud"
    compileSdk = 35
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.conecode.cloud"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
        buildConfigField("String", "DEFAULT_SERVER_URL", "\"\"")
    }

    packaging.jniLibs.useLegacyPackaging = true
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("cone-jni"))

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.webkit:webkit:1.12.1")
    testImplementation("junit:junit:4.13.2")
}

val buildTransport by tasks.registering(Exec::class) {
    val source = rootProject.layout.projectDirectory.dir("native")
    val output = layout.buildDirectory.dir("cone-jni")
    val ndk = providers.environmentVariable("ANDROID_NDK_HOME")
        .orElse(android.sdkDirectory.resolve("ndk/${android.ndkVersion}").path)
    inputs.files(source.asFileTree.matching {
        include("**/*.go", "go.mod", "go.sum", "build-android.sh")
        exclude("**/*_test.go")
    }).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("ndk", ndk)
    outputs.dir(output)
    workingDir(source)
    commandLine("sh", "build-android.sh", ndk.get(), output.get().asFile)
}
tasks.named("preBuild") { dependsOn(buildTransport) }
