import groovy.json.JsonSlurper
import java.util.Properties

plugins {
    kotlin("jvm") version "2.4.10"
}

repositories {
    mavenCentral()
    google()
}

val pluginManifest = JsonSlurper().parse(file("plugin.json")) as Map<*, *>
val pluginVersion = pluginManifest["versionName"] as String

val localProps = Properties().apply {
    val f = file("local.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

val androidSdkDir: File = run {
    val raw = providers.gradleProperty("androidSdk").orNull
        ?: localProps.getProperty("sdk.dir")
        ?: providers.environmentVariable("ANDROID_HOME").orNull
        ?: providers.environmentVariable("ANDROID_SDK_ROOT").orNull
        ?: error("Android SDK not found. Set ANDROID_HOME, ANDROID_SDK_ROOT, -PandroidSdk=..., or sdk.dir in local.properties")
    file(raw).also { require(it.isDirectory) { "Android SDK directory does not exist: $it" } }
}

val androidJar: File = file("$androidSdkDir/platforms")
    .listFiles()
    ?.filter { it.isDirectory && it.name.startsWith("android-") && File(it, "android.jar").isFile }
    ?.sortedByDescending { it.name.removePrefix("android-").substringBefore('.').toIntOrNull() ?: 0 }
    ?.firstOrNull()
    ?.let { File(it, "android.jar") }
    ?: error("No android.jar found under $androidSdkDir/platforms")

val d8Jar: File = file("$androidSdkDir/build-tools")
    .listFiles()
    ?.filter { it.isDirectory && File(it, "lib/d8.jar").isFile }
    ?.sortedByDescending { it.name }
    ?.firstOrNull()
    ?.let { File(it, "lib/d8.jar") }
    ?: error("No build-tools/*/lib/d8.jar found under $androidSdkDir/build-tools")

val sdk = file("lib/ampp-plugin-api-v1.jar")

dependencies {
    compileOnly(files(sdk, androidJar))
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.4.10")
    testImplementation(files(sdk, androidJar))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

tasks.withType<Test>().configureEach {
    doFirst {
        val nonAndroid = classpath.filter { it.name != "android.jar" }
        val androidOnly = classpath.filter { it.name == "android.jar" }
        classpath = nonAndroid + androidOnly
    }
}

kotlin {
    jvmToolchain(17)
}

tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val dexDir = layout.buildDirectory.dir("dex")
val dex = tasks.register<JavaExec>("dex") {
    dependsOn(tasks.jar)
    classpath = files(d8Jar)
    mainClass = "com.android.tools.r8.D8"
    val inputJars = files(tasks.jar.flatMap { it.archiveFile }, configurations.runtimeClasspath)
    inputs.files(inputJars, sdk, androidJar)
    outputs.dir(dexDir)
    doFirst { dexDir.get().asFile.mkdirs() }
    args(
        listOf(
            "--release",
            "--min-api",
            "31",
            "--lib",
            androidJar.absolutePath,
            "--classpath",
            sdk.absolutePath,
            "--output",
            dexDir.get().asFile.absolutePath,
        ) + inputJars.files.map { it.absolutePath },
    )
}

val codeJar = tasks.register<Zip>("codeJar") {
    dependsOn(dex)
    from(dexDir) { include("classes*.dex") }
    archiveFileName = "code.jar"
    destinationDirectory = layout.buildDirectory.dir("plugin-code")
}

tasks.register<Zip>("pluginZip") {
    dependsOn(codeJar, tasks.test)
    from(codeJar.flatMap { it.archiveFile })
    from("plugin.json")
    archiveFileName = "Tcrrry-Artist-Radio-Plugin-$pluginVersion.zip"
    destinationDirectory = layout.buildDirectory.dir("distributions")
}
