plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testImplementation(kotlin("test-junit"))
}

tasks.test {
    useJUnit()
}

tasks.register<JavaExec>("adaptiveBenchmark") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("dev.ghosticus.vectorlayers.core.AdaptiveBenchmarkKt")
    workingDir = rootDir
    maxHeapSize = "512m"
    args(providers.gradleProperty("runName").getOrElse("candidate"))
}

// Phase IV corpus: -PrunName=<folder> writes metrics and renders to fixtures/outputs/iv/<folder>.
tasks.register<JavaExec>("phaseIVBenchmark") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("dev.ghosticus.vectorlayers.core.PhaseIVBenchmarkKt")
    workingDir = rootDir
    maxHeapSize = "512m"
    args("fixtures/outputs/iv/" + providers.gradleProperty("runName").getOrElse("candidate"))
    providers.gradleProperty("artwork").orNull?.let { args(it.split(';')) }
}

// Simplify, smooth and round on the same corpus: node counts, visible change, gaps and time.
tasks.register<JavaExec>("phaseIVTools") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("dev.ghosticus.vectorlayers.core.PhaseIVToolsBenchmarkKt")
    workingDir = rootDir
    maxHeapSize = "512m"
    args("fixtures/outputs/iv/tools")
}

// Edited documents for scripts/validate-phase-iv.py.
tasks.register<JavaExec>("phaseIVExports") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("dev.ghosticus.vectorlayers.core.PhaseIVExportsKt")
    workingDir = rootDir
    maxHeapSize = "512m"
    args("fixtures/outputs/iv/exports")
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

tasks.register<JavaExec>("stacked") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("dev.ghosticus.vectorlayers.core.TestStackedPreviewKt")
    workingDir = rootDir
    maxHeapSize = "512m"
    args(providers.gradleProperty("input").getOrElse("fixtures/reference-inputs/bull.png"))
}
