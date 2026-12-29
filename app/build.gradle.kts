plugins {
    id("com.android.application")
}

// 版本号：CI 里用 GITHUB_RUN_NUMBER 自增；本地构建回退到 1
val runNumber: Int = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toIntOrNull() ?: 1

android {
    namespace = "com.inkstone.antforest"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.inkstone.antforest"
        minSdk = 26
        targetSdk = 34
        // 自动递增：1000 + 构建序号，每次构建都不同，便于覆盖安装/自动更新
        versionCode = 1000 + runNumber
        versionName = "1.0.$runNumber"
    }

    // 固定签名密钥（由 CI 首次构建时生成并提交），保证多次构建可覆盖安装
    val keystoreFile = file("antforest.jks")
    val hasKeystore = keystoreFile.exists()

    signingConfigs {
        if (hasKeystore) {
            create("stable") {
                storeFile = keystoreFile
                storePassword = "antforest"
                keyAlias = "antforest"
                keyPassword = "antforest"
            }
        }
    }

    buildTypes {
        getByName("debug") {
            isMinifyEnabled = false
            if (hasKeystore) {
                signingConfig = signingConfigs.getByName("stable")
            }
        }
        getByName("release") {
            isMinifyEnabled = false
            if (hasKeystore) {
                signingConfig = signingConfigs.getByName("stable")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}
