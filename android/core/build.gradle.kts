import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.openapitools.generator.gradle.plugin.tasks.GenerateTask

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.openapi.generator)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

// The client is generated from the server's schema at build time, into build/, never committed.
val generatedClient = layout.buildDirectory.dir("generated/openapi")

val generateClient by tasks.registering(GenerateTask::class) {
    generatorName = "kotlin"
    library = "jvm-okhttp4"
    inputSpec = rootProject.layout.projectDirectory.file("../server/openapi.json")
    outputDir = generatedClient
    packageName = "com.pixelbrew.koun.api"
    configOptions = mapOf(
        "serializationLibrary" to "kotlinx_serialization",
        "enumUnknownDefaultCase" to "true",
        "dateLibrary" to "java8",
        "sourceFolder" to "src/main/kotlin",
        "omitGradleWrapper" to "true",
        "omitGradlePluginVersions" to "true",
    )
    // The generated `Item` is a sealed class that none of its variants extend: see Item.kt.
    schemaMappings = mapOf("Item" to "com.pixelbrew.koun.core.Item")
    // Free-form objects (`CaptureEvent.data`) would be `Map<String, Any>`, which kotlinx.serialization cannot read.
    typeMappings = mapOf("AnyType" to "JsonElement")
    importMappings = mapOf("JsonElement" to "kotlinx.serialization.json.JsonElement")
    generateApiTests = false
    generateModelTests = false
    generateApiDocumentation = false
    generateModelDocumentation = false
}

sourceSets.main {
    kotlin.srcDir(generatedClient.map { it.dir("src/main/kotlin") })
}

tasks.compileKotlin {
    dependsOn(generateClient)
}

dependencies {
    api(libs.okhttp)
    api(libs.kotlinx.serialization.json)
    api(libs.kotlinx.coroutines.core)
    implementation(libs.okhttp.sse)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
