plugins {
    id("com.android.application")
}

android {
    namespace = "jp.kitakaze.hisho"
    compileSdk = 35

    defaultConfig {
        applicationId = "jp.kitakaze.hisho"
        minSdk = 29
        targetSdk = 34
        // GitHubでビルドするたびに番号が上がるので、上書きインストールで更新できる
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.1." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }

    signingConfigs {
        // 鍵はリポジトリに置かず、GitHubのシークレットからビルド時にだけ受け取る
        create("release") {
            storeFile = file(System.getenv("KEYSTORE_FILE") ?: "release.jks")
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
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

