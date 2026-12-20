plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation(kotlin("test-junit"))
}

tasks.test {
    useJUnit()
}

tasks.register<JavaExec>("preview") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("dev.ghosticus.vectorlayers.core.TestPreviewKt")
    workingDir = rootDir
    maxHeapSize = "512m"
    args(providers.gradleProperty("input").getOrElse("fixtures/reference-inputs/dog.png"))
}

tasks.register<JavaExec>("quality") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("dev.ghosticus.vectorlayers.core.TestQualityPreviewKt")
    workingDir = rootDir
    maxHeapSize = "512m"
    args(providers.gradleProperty("input").getOrElse("fixtures/reference-inputs/bull.png"))
}
