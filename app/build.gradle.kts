import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "dev.mollikey.app"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.mollikey.app"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        if (project.findProperty("mollikey.preserveDevice")?.toString() == "true") {
            testInstrumentationRunnerArguments["preserveDeviceClipboard"] = "true"
        }
    }
    buildTypes {
        release {
            // Shrink and optimise release builds. Signing is intentionally not configured here: production keys are
            // external credentials and never live in the repository.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging { resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1") }
    sourceSets {
        getByName("androidTest") {
            assets.srcDir(layout.buildDirectory.dir("generated/mollikeyTestAssets").get().asFile)
        }
    }
}

val pinyinPackSource = rootProject.file("../-mollikey-packs/packs/chinese-pinyin.mollikey")
val runesPackSource = rootProject.file("../-mollikey-packs/packs/runes-example.mollikey")
val stagedTestAssetsDir = layout.buildDirectory.dir("generated/mollikeyTestAssets")
val stageAndroidTestPinyinPack = tasks.register<Sync>("stageAndroidTestPinyinPack") {
    into(stagedTestAssetsDir)
    if (pinyinPackSource.isFile) {
        from(pinyinPackSource)
    }
    if (runesPackSource.isFile) {
        from(runesPackSource)
    }
}

tasks.matching { it.name.contains("AndroidTest") && (it.name.endsWith("Assets") || it.name.startsWith("lintAnalyze") || it.name.endsWith("LintModel") || it.name.endsWith("SourceSetPaths")) }.configureEach {
    dependsOn(stageAndroidTestPinyinPack)
}
dependencies {
    implementation(project(":core"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.12.0")
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    // Familiar platform symbols in place of words (D52); unused icons are removed from release builds by R8.
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.customview:customview:1.2.0")
    // D80: Android 11+ inline autofill chips in the bar (the style the platform draws them in).
    implementation("androidx.autofill:autofill:1.3.0")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    // UI-only authoring certification (D41): drive the editor as a user does; answer the system file picker with real files.
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.09.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    // Accessibility Test Framework checks in Compose UI tests (targets, labels, contrast).
    androidTestImplementation("androidx.compose.ui:ui-test-junit4-accessibility")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation("androidx.test.espresso:espresso-intents:3.7.0")
}

// SEC-001 / D58: MolliKey has no network permission. A library could add one when manifests are merged, so every
// merged manifest is checked after it is made, and the build fails if one asks for the network.
tasks.matching { it.name.startsWith("process") && it.name.endsWith("MainManifest") }.configureEach {
    doLast {
        val forbidden = listOf("android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE", "android.permission.ACCESS_WIFI_STATE")
        outputs.files.asFileTree.matching { include("**/AndroidManifest.xml") }.forEach { f ->
            val asked = Regex("""uses-permission[^>]*android:name="([^"]+)"""").findAll(f.readText()).map { it.groupValues[1] }.filter { it in forbidden }.toList()
            if (asked.isNotEmpty()) throw GradleException("MolliKey must stay offline (SEC-001, D58), but ${f.path} asks for $asked")
        }
    }
}

// Verify release packaging: offline manifest, zero network API descriptors, and zero dev.mollikey.* test hooks in DEX/mapping.
tasks.matching { it.name == "assembleRelease" }.configureEach {
    doLast {
        val manifestFile = layout.buildDirectory.file("intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml").get().asFile
        if (!manifestFile.isFile) throw GradleException("Missing merged release manifest at ${manifestFile.path}")
        val forbiddenPerms = listOf(
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.ACCESS_WIFI_STATE",
            "android.permission.CHANGE_NETWORK_STATE",
            "android.permission.CHANGE_WIFI_STATE",
        )
        val asked = Regex("""uses-permission[^>]*android:name="([^"]+)"""").findAll(manifestFile.readText())
            .map { it.groupValues[1] }.filter { it in forbiddenPerms }.toList()
        if (asked.isNotEmpty()) throw GradleException("Release manifest asks for forbidden permissions: $asked")

        val mappingFile = layout.buildDirectory.file("outputs/mapping/release/mapping.txt").get().asFile
        if (!mappingFile.isFile) throw GradleException("Missing release R8 mapping at ${mappingFile.path}")
        val testHookLineRegex = Regex("""dev\.mollikey\.[^\s:]*(?:TestHooks|ForTest\b|liveService\b|VariantBridge)""")
        val forbiddenNetLineRegex = Regex("""(?:java\.net\.|javax\.net\.|android\.net\.(?:ConnectivityManager|Network|wifi\.))""")
        mappingFile.useLines { lines ->
            val badLines = lines.filter { line ->
                !line.trimStart().startsWith("#") && (testHookLineRegex.containsMatchIn(line) || forbiddenNetLineRegex.containsMatchIn(line))
            }.take(10).toList()
            if (badLines.isNotEmpty()) throw GradleException("Release mapping.txt contains forbidden entries: $badLines")
        }

        val apkDir = layout.buildDirectory.dir("outputs/apk/release").get().asFile
        val apks = apkDir.listFiles { f -> f.isFile && f.extension == "apk" }.orEmpty()
        if (apks.isEmpty()) throw GradleException("No release APK found in ${apkDir.path}")
        val forbiddenDexMarkers = listOf(
            "Landroid/net/ConnectivityManager;",
            "Landroid/net/wifi/",
            "Ljava/net/Socket;",
            "Ljava/net/ServerSocket;",
            "Ljava/net/HttpURLConnection;",
            "Ljavax/net/ssl/",
            "Ldev/mollikey/app/TestHooks;",
            "Ldev/mollikey/app/VariantBridge;",
            "liveService",
        )
        val devForTestRegex = Regex("""dev/mollikey/[A-Za-z0-9_/$]*ForTest""")
        for (apk in apks) {
            ZipFile(apk).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (!entry.name.endsWith(".dex")) continue
                    val dexText = zip.getInputStream(entry).readBytes().toString(Charsets.ISO_8859_1)
                    val hits = forbiddenDexMarkers.filter { dexText.contains(it) }
                    val forTestHits = devForTestRegex.findAll(dexText).map { it.value }.distinct().take(5).toList()
                    if (hits.isNotEmpty() || forTestHits.isNotEmpty()) {
                        throw GradleException("${apk.name}/${entry.name} contains forbidden markers: $hits $forTestHits")
                    }
                }
            }
        }
    }
}
