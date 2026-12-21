import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.doro.terminal.shell"
    compileSdk = 37
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "com.linuxhub.myth"
        minSdk = 28
        targetSdk = 28
        versionCode = 204
        versionName = "Myth-Hera"

        // 测试副本：`-PtestSuffix=.test` 会产出**另一个包名**的 release 包
        // （同一签名、非 debuggable、独立数据目录），与正式包并存互不影响。
        // 不传这个参数时，产物与正式包完全一致（包名/版本名都不变）。
        (project.findProperty("testSuffix") as String?)?.let {
            applicationIdSuffix = it
            versionNameSuffix = "-test"
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
        ndk {
            abiFilters += "arm64-v8a"
        }
        // WD（Wayland 直连）呈现链：Anland 协议 + SurfaceControl 上屏。
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=none")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        // 正式投用：签名材料放在仓库外（~/.lotusai/signing），密码不进版本库。
        // 旧版 release（Myth-Prometheus）用的是同一套密钥，包名也从 .husk 收到
        // com.linuxhub.myth，升级链保持连续。
        create("release") {
            val propsFile = File(System.getProperty("user.home"), ".lotusai/signing/keystore.properties")
            if (propsFile.isFile) {
                val props = Properties().apply { propsFile.inputStream().use { load(it) } }
                storeFile = File(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
            // README promises APK Signature Scheme v3. minSdk is 28
            // (Android 9), where v3 is supported for the install/update chain.
            enableV3Signing = true
        }
    }

    buildTypes {
        debug {
            // 测试包默认单独一个 applicationId，避免验证时覆盖正式包的数据。
            // -PdebugSamePackage=true 时保留正式包名，用同一签名覆盖安装，
            // 仅用于需要 run-as 读取现有容器数据的真机回归。
            if (project.findProperty("debugSamePackage") != "true") {
                applicationIdSuffix = ".husk"
            }
            signingConfig = signingConfigs.getByName("release")
        }
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    lint {
        // 这是侧载分发的包，不走 Google Play；targetSdk 28 是容器运行时的硬要求
        // （/data 目录布局与 SELinux 域），不能被 Play 的 targetSdk 门槛拦下来。
        checkReleaseBuilds = false
        abortOnError = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    
    androidResources {
        // 系统镜像内部已经是 gzip。它故意不叫 .gz：aapt 会把 *.gz 资源在打包时
        // 「自动解开」并去掉后缀（实测 1.4GB 镜像被打成 4.1GB 的裸 tar），
        // 所以用 .bin 存放，这里声明不压缩，原样进 APK。
        noCompress += listOf("tar", "bin", "tgz")
        // Preserve retained research assets on disk without shipping every
        // incompatible runtime in the 24.04 APK. The 26.04 and legacy
        // bootstrap artifacts remain available to their own source routes.
        ignoreAssetsPattern =
            "bootstrap-arm64.tar:gnome-26.04-arm64.tar:ubuntu-base-26.04.1-base-arm64.tar.gz"
    }

    sourceSets {
        getByName("main") {
            // Keep the validated fallback for normal builds, but never package
            // it together with a freshly rebuilt Xlorie. AGP silently chooses
            // one duplicate, which can otherwise ship stale native capture code.
            if (project.findProperty("rebuildX11Native") != "true") {
                jniLibs.srcDir("src/main/jniLibs-fallback")
            }
        }
    }
}

// Force use of ARM64 binaries for AAPT2 in Proot environment
configurations.all {
    resolutionStrategy.eachDependency {
        if (requested.group == "com.android.tools.build" && requested.name == "aapt2") {
            useTarget("com.android.tools.build:aapt2:${'$'}{requested.version}:linux-aarch64")
        }
    }
}

dependencies {

    implementation(files("libs/liquidglass-release.aar"))
    implementation(project(":terminal-view"))
    implementation(project(":x11-lorie"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.6.1")
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.kyant.backdrop)
    implementation(libs.kyant.shapes)
    // Shizuku：实验室功能用来以 shell 身份跑 am / settings / 窗口管理
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")
    testImplementation(libs.junit)
    testImplementation("org.json:json:20240303")
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}
