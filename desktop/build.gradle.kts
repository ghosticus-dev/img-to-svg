import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

/** Desktop release version; the Windows executable's file version is derived from it. */
val appVersion = "0.4.1"

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.8.1")

    testImplementation(kotlin("test-junit"))
    testImplementation(compose.desktop.uiTestJUnit4)
}

tasks.test {
    useJUnit()
    maxHeapSize = "1g"
    // Optional private reference images for the reference regression test; skipped when absent.
    systemProperty("imgtosvg.references", rootProject.file("fixtures/reference-inputs").absolutePath)
    systemProperty("imgtosvg.androidProjects", rootProject.file("fixtures/android-projects").absolutePath)
    systemProperty("java.awt.headless", "true")
    // -PuiShots=<folder> saves screenshots of the interface tests there.
    systemProperty("uiShots", providers.gradleProperty("uiShots").getOrElse(""))
}

val macHost = System.getProperty("os.name").startsWith("Mac")
val iconPath = if (macHost) "icon/Img-to-SVG.icns" else "icon/Img-to-SVG.ico"

compose.desktop {
    application {
        mainClass = "dev.ghosticus.vectorlayers.desktop.MainKt"
        jvmArgs += listOf("-Dimgtosvg.version=$appVersion", "-Dfile.encoding=UTF-8", "-Xss4m")
        // About 768 MiB of heap on a 4 GiB Intel Mac, leaving room for native graphics and macOS.
        if (macHost && System.getProperty("os.arch") == "x86_64") {
            jvmArgs += listOf("-XX:MaxRAMPercentage=18.75")
        }
        nativeDistributions {
            // Only the application image (createDistributable) is used; no installer is produced.
            targetFormats(if (macHost) TargetFormat.Dmg else TargetFormat.Msi)
            packageName = "Img-to-SVG"
            packageVersion = appVersion
            description = "Img-to-SVG: layered vector artwork from flat-color illustrations"
            vendor = "ghosticus-dev"
            copyright = "Copyright 2026 ghosticus-dev"
            // A minimal runtime: what jdeps reports (suggestRuntimeModules: jdk.unsupported; java.xml
            // through java.desktop) plus jdk.accessibility, the Java Access Bridge that Compose uses to
            // expose the UI to Windows screen readers. java.instrument (the coroutines debug agent) is
            // deliberately left out.
            modules("java.desktop", "java.xml", "jdk.unsupported")
            if (!macHost) modules("jdk.accessibility")
            macOS {
                bundleID = "dev.ghosticus.imgtosvg"
                // jpackage requires a positive first component on macOS.
                packageVersion = "1.4.1"
                iconFile.set(layout.buildDirectory.file("icon/Img-to-SVG.icns"))
            }
            windows {
                iconFile.set(layout.buildDirectory.file("icon/Img-to-SVG.ico"))
                console = false
                dirChooser = true
                perUserInstall = true
                menuGroup = "Img-to-SVG"
                upgradeUuid = "6d3b6a52-5c0e-4a7e-9d48-2f2f8b3f7c11"
            }
        }
    }
}

// ---- Portable distribution -------------------------------------------------------------

/** Renders the executable icon from the logo paths in the app (see IconFile), so no binary is stored. */
val desktopIcon by tasks.registering(JavaExec::class) {
    val output = layout.buildDirectory.file(iconPath)
    dependsOn("testClasses")
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("dev.ghosticus.vectorlayers.desktop.IconFile")
    args(output.get().asFile.path)
    inputs.files(sourceSets.main.get().output, sourceSets.test.get().output)
    outputs.file(output)
}
tasks.configureEach {
    if (name == "createDistributable" || (name.startsWith("package") && name != "packageTests")) dependsOn(desktopIcon)
}

/**
 * Lists every library in the packaged runtime classpath with the license its POM declares,
 * so the notice that ships with the ZIP always matches the dependencies actually bundled.
 */
val thirdPartyNotices by tasks.registering {
    val runtime = configurations.named("runtimeClasspath")
    val header = file("packaging/THIRD-PARTY-NOTICES.header.txt")
    val licenseDir = file("packaging/licenses")
    val output = layout.buildDirectory.file("notices/THIRD-PARTY-NOTICES.txt")
    inputs.files(runtime)
    inputs.file(header)
    inputs.dir(licenseDir)
    outputs.file(output)
    doLast {
        val modules = runtime.get().incoming.resolutionResult.allComponents
            .mapNotNull { it.id as? ModuleComponentIdentifier }
            .sortedWith(compareBy({ it.group }, { it.module }))
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        fun pom(group: String, module: String, version: String): org.w3c.dom.Document? {
            val config = configurations.detachedConfiguration(dependencies.create("$group:$module:$version@pom")).apply {
                isTransitive = false
            }
            val file = config.resolve().singleOrNull() ?: return null
            return factory.newDocumentBuilder().parse(file)
        }
        fun org.w3c.dom.Element.child(name: String): org.w3c.dom.Element? {
            val nodes = childNodes
            for (i in 0 until nodes.length) {
                val n = nodes.item(i)
                if (n is org.w3c.dom.Element && n.tagName == name) return n
            }
            return null
        }
        fun licensesOf(group: String, module: String, version: String, depth: Int = 0): List<Pair<String, String>> {
            val doc = pom(group, module, version) ?: return emptyList()
            val root = doc.documentElement
            val licenses = root.child("licenses")?.let { list ->
                val nodes = list.getElementsByTagName("license")
                (0 until nodes.length).map { i ->
                    val e = nodes.item(i) as org.w3c.dom.Element
                    (e.child("name")?.textContent?.trim() ?: "") to (e.child("url")?.textContent?.trim() ?: "")
                }
            }.orEmpty()
            if (licenses.isNotEmpty() || depth > 3) return licenses
            val parent = root.child("parent") ?: return emptyList()
            return licensesOf(parent.child("groupId")!!.textContent.trim(), parent.child("artifactId")!!.textContent.trim(),
                parent.child("version")!!.textContent.trim(), depth + 1)
        }
        val text = StringBuilder(header.readText().trimEnd()).append("\n\n")
        text.append("JAVA LIBRARIES IN app/ (${modules.size})\n")
        text.append("=".repeat(72)).append("\n\n")
        val unknown = mutableListOf<String>()
        for (m in modules) {
            val licenses = licensesOf(m.group, m.module, m.version)
            if (licenses.isEmpty()) unknown += "${m.group}:${m.module}"
            text.append("${m.group}:${m.module}:${m.version}\n")
            for ((name, url) in licenses) text.append("    License: $name${if (url.isNotEmpty()) " <$url>" else ""}\n")
            if (licenses.isEmpty()) text.append("    License: not declared in the POM\n")
        }
        if (unknown.isNotEmpty()) logger.warn("No license declared for: ${unknown.joinToString()}")
        text.append("\n\nLICENSE TEXTS\n").append("=".repeat(72)).append("\n")
        licenseDir.listFiles()!!.filter { it.isFile }.sortedBy { it.name }.forEach { f ->
            text.append("\n----- ${f.name} ").append("-".repeat((60 - f.name.length).coerceAtLeast(4))).append("\n\n")
            text.append(f.readText().trimEnd()).append("\n")
        }
        output.get().asFile.apply { parentFile.mkdirs() }.writeText(text.toString().replace("\r\n", "\n").replace("\n", "\r\n"))
    }
}

/** Builds build/dist/Img-to-SVG-Windows-x64.zip: the jpackage application image plus notices. */
if (macHost) {
    tasks.register<Exec>("portableZip") {
        group = "distribution"
        dependsOn("createDistributable", thirdPartyNotices)
        workingDir(rootDir)
        commandLine("bash", "scripts/package-macos.sh", appVersion)
    }
} else tasks.register<Zip>("portableZip") {
    group = "distribution"
    description = "Packages the standalone Windows x64 application image as a portable ZIP."
    dependsOn("createDistributable")
    archiveFileName.set("Img-to-SVG-Windows-x64.zip")
    destinationDirectory.set(rootProject.layout.buildDirectory.dir("dist"))
    from(layout.buildDirectory.dir("compose/binaries/main/app"))
    from(thirdPartyNotices) { into("Img-to-SVG") }
    from("packaging/README.txt") { into("Img-to-SVG") }
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

/** Runs the headless self-check from the build, optionally with reference images (-Pimages=a.png;b.png). */
tasks.register<JavaExec>("selfCheck") {
    group = "verification"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("dev.ghosticus.vectorlayers.desktop.MainKt")
    val report = layout.buildDirectory.dir("self-check").get().asFile.path
    val images = providers.gradleProperty("images").map { it.split(';').filter(String::isNotBlank) }.getOrElse(emptyList())
    args(listOf("--self-check", report) + images)
}
