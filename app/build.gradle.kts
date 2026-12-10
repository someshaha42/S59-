import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

val appVersion = Properties().apply { rootProject.file("version.properties").inputStream().use { load(it) } }

android {
  namespace = "app.absentmotion"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  packaging {
    jniLibs { useLegacyPackaging = true }
    dex { useLegacyPackaging = true }
  }

  androidResources {
    ignoreAssetsPatterns += listOf("!.svn", "!.git", "!.ds_store", "!*.scc", ".*", "<dir>_*", "!CVS", "!thumbs.db", "!picasa.ini", "!*~", "!absent_bg.abg")
  }

  defaultConfig {
    applicationId = "com.aistudio.absentmotion.amfskx"
    minSdk = 36
    targetSdk = 36
    maxSdk = 36
    versionCode = appVersion.getProperty("versionCode").toInt()
    versionName = appVersion.getProperty("versionName")

    ndk {
      abiFilters.clear()
      abiFilters += "arm64-v8a"
    }

    manifestPlaceholders["appLabel"] = "AbsentMotion"
    manifestPlaceholders["variant"] = "foss"
    buildConfigField("boolean", "COMPATIBLE", "false")
    buildConfigField("boolean", "TOOL_VERIFY_OFF", "false")
    buildConfigField("String", "FLAVOR", "\"foss\"")

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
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
  testOptions { unitTests { isIncludeAndroidResources = true } }
  lint {
    disable += listOf("ExtraTranslation", "MissingDefaultResource")
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = false
  }
  sourceSets {
    named("main") {
      kotlin.directories += "src/shared/kotlin"
      res.directories += "src/shared/res"
    }
  }
}

abstract class PackLanguages : DefaultTask() {
  @get:InputDirectory
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val source: DirectoryProperty
  @get:OutputDirectory
  abstract val output: DirectoryProperty

  @TaskAction
  fun pack() {
    val from = source.get().asFile
    val to = output.get().asFile
    to.deleteRecursively()
    val languages = from.resolve("help").listFiles().orEmpty()
      .filter { it.isDirectory && it.name !in setOf("assets", "effects") }
      .map { it.name }.sorted()
    val packed = languages.map { "help/$it/" } + "effects/i18n/"
    from.walkTopDown().filter { it.isFile && !it.name.startsWith(".") }.forEach { file ->
      val path = file.relativeTo(from).invariantSeparatorsPath
      if (packed.none(path::startsWith)) file.copyTo(to.resolve(path))
    }
    for (language in languages) {
      val files = (from.resolve("help/$language").walkTopDown() + from.resolve("effects/i18n/$language.json"))
        .filter { it.isFile && !it.name.startsWith(".") }
        .map { it.relativeTo(from).invariantSeparatorsPath to it.readBytes() }
        .sortedBy { it.first }.toList()
      val digest = MessageDigest.getInstance("SHA-256")
      files.forEach { (path, bytes) -> digest.update(path.toByteArray()); digest.update(bytes) }
      val target = to.resolve("langpacks/$language.pack").apply { parentFile.mkdirs() }
      val zipped = object : GZIPOutputStream(target.outputStream().buffered()) {
        init { def.setLevel(Deflater.BEST_COMPRESSION) }
      }
      DataOutputStream(zipped).use { out ->
        out.writeUTF(digest.digest().joinToString("") { "%02x".format(it) }.take(16))
        for ((path, bytes) in files) {
          out.writeUTF(path)
          out.writeInt(bytes.size)
          out.write(bytes)
        }
        out.writeUTF("")
      }
    }
  }
}

val packLanguages = tasks.register<PackLanguages>("packLanguages") {
  source.set(layout.projectDirectory.dir("src/shared/assets"))
  output.set(layout.buildDirectory.dir("generated/amAssets"))
}

androidComponents {
  onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(packLanguages, PackLanguages::output)
  }
}

secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.camera.camera2)
  implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.foundation)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.exifinterface)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.zxing.core)
  implementation(libs.brotli.dec)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
}
