import groovy.json.JsonOutput

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

private val sharedGroups = listOf(
    "androidx.collection",
    "androidx.compose.animation",
    "androidx.compose.foundation",
    "androidx.compose.material",
    "androidx.compose.material3",
    "androidx.compose.runtime",
    "androidx.compose.ui",
    "androidx.lifecycle",
    "androidx.savedstate",
    "io.github.bytejuno.theta",
)

private val sharedModules = listOf(
    "org.jetbrains.kotlin" to "kotlin-stdlib",
    "org.jetbrains.kotlin" to "kotlin-stdlib-common",
    "org.jetbrains.kotlin" to "kotlin-stdlib-jdk7",
    "org.jetbrains.kotlin" to "kotlin-stdlib-jdk8",
    "org.jetbrains.kotlinx" to "kotlinx-coroutines-android",
    "org.jetbrains.kotlinx" to "kotlinx-coroutines-bom",
    "org.jetbrains.kotlinx" to "kotlinx-coroutines-core",
    "org.jetbrains.kotlinx" to "kotlinx-coroutines-core-jvm",
    "org.jetbrains.kotlinx" to "kotlinx-serialization-bom",
    "org.jetbrains.kotlinx" to "kotlinx-serialization-core",
    "org.jetbrains.kotlinx" to "kotlinx-serialization-core-jvm",
    "org.jetbrains.kotlinx" to "kotlinx-serialization-json",
    "org.jetbrains.kotlinx" to "kotlinx-serialization-json-jvm",
)

abstract class GenerateColorOsManifests : DefaultTask() {
    @get:Input abstract val pluginId: Property<String>
    @get:Input abstract val pluginName: Property<String>
    @get:Input abstract val pluginSummary: Property<String>
    @get:Input abstract val pluginLocales: MapProperty<String, Map<String, String>>
    @get:Input abstract val pluginVersion: Property<String>
    @get:Input abstract val pluginVersionCode: Property<Int>
    @get:Input abstract val apiLevel: Property<Int>
    @get:Input abstract val entry: Property<String>
    @get:Input abstract val hookEntry: Property<String>
    @get:Input abstract val hookTargets: ListProperty<String>
    @get:Input abstract val provides: ListProperty<String>
    @get:Input abstract val declares: ListProperty<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val pluginManifest = linkedMapOf(
            "schema" to 1,
            "id" to pluginId.get(),
            "name" to pluginName.get(),
            "summary" to pluginSummary.get(),
            "locales" to pluginLocales.get(),
            "version" to pluginVersion.get(),
            "versionCode" to pluginVersionCode.get(),
            "type" to "dex",
            "apiLevel" to apiLevel.get(),
            "entry" to entry.get(),
            "provides" to provides.get(),
            "declares" to declares.get(),
            "requires" to linkedMapOf("root" to true, "lsposed" to true),
            "hooks" to emptyList<Any>(),
        )
        outputDir.file("theta-plugin.json").get().asFile.writeText(
            JsonOutput.prettyPrint(JsonOutput.toJson(pluginManifest)) + "\n",
            Charsets.UTF_8,
        )

        val targets = hookTargets.get()
        val hookManifest = linkedMapOf(
            "schema" to 1,
            "id" to pluginId.get(),
            "version" to pluginVersionCode.get(),
            "apiLevel" to apiLevel.get(),
            "target" to targets.first(),
            "targets" to targets,
            "entry" to hookEntry.get(),
        )
        outputDir.file("theta-hook.json").get().asFile.writeText(
            JsonOutput.prettyPrint(JsonOutput.toJson(hookManifest)) + "\n",
            Charsets.UTF_8,
        )
    }
}

val releaseStoreFile = providers.environmentVariable("COLOROS_RELEASE_STORE_FILE").orNull
val releaseStorePassword = providers.environmentVariable("COLOROS_RELEASE_STORE_PASSWORD").orNull
val releaseKeyAlias = providers.environmentVariable("COLOROS_RELEASE_KEY_ALIAS").orNull
val releaseKeyPassword = providers.environmentVariable("COLOROS_RELEASE_KEY_PASSWORD").orNull

android {
    namespace = "io.github.bytejuno.theta.plugin.coloros"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.bytejuno.theta.plugin.coloros"
        minSdk = 33
        targetSdk = 37
        versionCode = 14
        versionName = "1.6.0"
    }

    signingConfigs {
        if (!releaseStoreFile.isNullOrBlank()) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

androidComponents {
    onVariants { variant ->
        sharedGroups.forEach { group ->
            variant.runtimeConfiguration.exclude(mapOf("group" to group))
        }
        sharedModules.forEach { (group, module) ->
            variant.runtimeConfiguration.exclude(mapOf("group" to group, "module" to module))
        }

        val output = variant.outputs.single()
        val taskName = "generate${variant.name.replaceFirstChar(Char::uppercase)}ColorOsManifests"
        val task = tasks.register<GenerateColorOsManifests>(taskName) {
            pluginId.set("io.github.bytejuno.theta.plugin.coloros")
            pluginName.set("ColorOS Deep Integration Suite")
            pluginSummary.set(
                "Unified ColorOS deep-hook and AI Memory plugin: power-key wakeup, Breeno & Direct capture, SystemUI navigation assist, background Virtual Display patch, and read-only AI Memory & personal tools.",
            )
            pluginLocales.set(
                linkedMapOf(
                    "zh" to linkedMapOf(
                        "name" to "ColorOS 深度集成套件",
                        "summary" to "ColorOS 深度 Hook 与 AI 闪记集成插件：支持电源键唤醒、小布与识屏直达、系统导航辅助、后台虚拟屏补丁，以及 AI 闪记与便签闹钟只读工具。",
                    ),
                    "en" to linkedMapOf(
                        "name" to "ColorOS Deep Integration Suite",
                        "summary" to "Unified ColorOS deep-hook and AI Memory plugin: power-key wakeup, Breeno & Direct capture, SystemUI navigation assist, background Virtual Display patch, and read-only AI Memory & personal tools.",
                    ),
                ),
            )
            pluginVersion.set(output.versionName.map { requireNotNull(it) })
            pluginVersionCode.set(output.versionCode.map { requireNotNull(it) })
            apiLevel.set(2)
            entry.set("io.github.bytejuno.theta.plugin.coloros.ColorOsSuitePlugin")
            hookEntry.set("io.github.bytejuno.theta.plugin.coloros.hook.ColorOsSuiteHook")
            hookTargets.set(
                listOf(
                    "system",
                    "com.android.systemui",
                    "com.heytap.speechassist",
                    "com.coloros.colordirectservice",
                    "com.oplus.aimemory",
                ),
            )
            provides.set(listOf("tool", "settings"))
            declares.set(listOf("root"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(task, GenerateColorOsManifests::outputDir)
    }
}

dependencies {
    compileOnly("io.github.bytejuno.theta:theta-sdk:0.1.0-SNAPSHOT")
    compileOnly(platform("androidx.compose:compose-bom:2026.09.00"))
    compileOnly("androidx.compose.material3:material3")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    compileOnly("org.jetbrains.kotlinx:kotlinx-serialization-json:1.12.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("io.github.bytejuno.theta:theta-sdk:0.1.0-SNAPSHOT")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.12.0")
}
