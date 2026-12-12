import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    `java-library`
}

group = providers.gradleProperty("group").get()
version = providers.gradleProperty("version").get()

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    withSourcesJar()
}

repositories {
    mavenCentral()
    maven {
        url = uri("https://josm.openstreetmap.de/repository/releases/")
    }
}

val josm19555HostFiles = providers.gradleProperty("josm19555HostJar").orNull?.let { rawPath ->
    val hostJar = file(rawPath)
    // Official Linux Java 11 packaging for revision 19555. All 5,659 compared
    // class entries, service descriptors, and EPSG data matched. Graphics,
    // manifest, signatures, and REVISION presentation resources differ from
    // the blocked Maven JAR.
    // This establishes a compatible host runtime, not full-JAR byte identity.
    val expectedSize = 21_355_074L
    val expectedSha256 = "d2e2310e24fdf8f4b2d18094997446e443d5894e86f6eeac27a4241bad40338e"
    if (providers.gradleProperty("josmVersion").get() != "19555") {
        throw GradleException("josm19555HostJar is only valid with josmVersion=19555")
    }
    if (!Files.isRegularFile(hostJar.toPath(), LinkOption.NOFOLLOW_LINKS)) {
        throw GradleException("josm19555HostJar must name an existing regular file")
    }
    if (hostJar.length() != expectedSize) {
        throw GradleException("josm19555HostJar has an unexpected file size")
    }
    val digest = MessageDigest.getInstance("SHA-256")
    hostJar.inputStream().buffered().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
    if (actualSha256 != expectedSha256) {
        throw GradleException("josm19555HostJar has an unexpected SHA-256")
    }
    val revision = try {
        ZipFile(hostJar).use { zip ->
            val entry = zip.getEntry("REVISION")
                ?: throw GradleException("josm19555HostJar has no bounded REVISION entry")
            if (entry.size !in 0L..4096L) {
                throw GradleException("josm19555HostJar has no bounded REVISION entry")
            }
            val bytes = zip.getInputStream(entry).use { input ->
                val content = input.readNBytes(4097)
                if (content.size > 4096) {
                    throw GradleException("josm19555HostJar has no bounded REVISION entry")
                }
                content
            }
            Regex("(?m)^Revision:\\s*(\\d+)\\s*$")
                .find(bytes.toString(Charsets.UTF_8))?.groupValues?.get(1)
                ?: throw GradleException("josm19555HostJar REVISION is not recognized")
        }
    } catch (error: GradleException) {
        throw error
    } catch (error: Exception) {
        throw GradleException("josm19555HostJar is not a readable JAR", error)
    }
    if (revision != "19555") {
        throw GradleException("josm19555HostJar must have REVISION 19555")
    }
    files(hostJar)
}

sourceSets {
    create("tools") {
        java.srcDir("src/tools/java")
        compileClasspath += sourceSets["main"].output + configurations["compileClasspath"]
        runtimeClasspath += output + compileClasspath + configurations["runtimeClasspath"]
    }
}

dependencies {
    if (josm19555HostFiles == null) {
        compileOnly("org.openstreetmap.josm:josm:${providers.gradleProperty("josmVersion").get()}")
        testImplementation("org.openstreetmap.josm:josm:${providers.gradleProperty("josmVersion").get()}")
        "toolsImplementation"("org.openstreetmap.josm:josm:${providers.gradleProperty("josmVersion").get()}")
    } else {
        compileOnly(josm19555HostFiles)
        testImplementation(josm19555HostFiles)
        "toolsImplementation"(josm19555HostFiles)
    }

    testImplementation(platform("org.junit:junit-bom:5.12.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(17)
}

tasks.test {
    val validationProfile = providers.gradleProperty("validationProfile")
    val fixtureArchives = listOf(
        "fixtureRegressionArchive" to "wayheatmaptracer.fixtureRegressionArchive",
        "heatmapFixtureArchive" to "wayheatmaptracer.heatmapFixtureArchive",
        "sparseCorridorDebugArchive" to "wayheatmaptracer.sparseCorridorDebugArchive"
    )
    inputs.property("validationProfile", validationProfile.orNull ?: "default")
    fixtureArchives.forEach { (gradleName, _) ->
        inputs.property(gradleName, providers.gradleProperty(gradleName).orNull ?: "missing")
    }
    inputs.files(fixtureArchives.mapNotNull { (gradleName, _) ->
        providers.gradleProperty(gradleName).orNull?.let { file(it) }
    })
    doFirst {
        when (validationProfile.orNull) {
            null -> Unit
            "public" -> Unit
            "rc" -> fixtureArchives.forEach { (gradleName, _) ->
                val archive = providers.gradleProperty(gradleName).orNull
                    ?: throw GradleException("RC validation requires -P$gradleName=<archive>")
                if (!file(archive).isFile) {
                    throw GradleException("RC validation archive is missing: $gradleName")
                }
            }
            else -> throw GradleException("validationProfile must be public or rc")
        }
    }
    if (validationProfile.orNull == "public") {
        useJUnitPlatform { excludeTags("private-fixture") }
    } else {
        useJUnitPlatform()
    }
    if (validationProfile.orNull == "rc") {
        fixtureArchives.forEach { (gradleName, systemName) ->
            providers.gradleProperty(gradleName).orNull?.let { archive ->
                systemProperty(systemName, file(archive).absolutePath)
            }
        }
    }
}

tasks.register<JavaExec>("extractJosmTmsCache") {
    group = "tools"
    description = "Extracts selected tiles from a JOSM TMS_BLOCK_v2 cache directory"
    classpath = sourceSets["tools"].runtimeClasspath
    mainClass.set("org.openstreetmap.josm.plugins.wayheatmaptracer.tools.JosmTileCacheExtractor")
}

tasks.register<JavaExec>("v022Replay") {
    group = "verification"
    description = "Runs strict offline Format-15 production replay from a manifest"
    classpath = sourceSets["tools"].runtimeClasspath
    mainClass.set("org.openstreetmap.josm.plugins.wayheatmaptracer.v022.V022ReplayTool")
}

tasks.register<JavaExec>("v022GenerateFixtures") {
    group = "verification"
    description = "Generates the deterministic public v0.22 analytic-fixture manifest"
    classpath = sourceSets["tools"].runtimeClasspath
    mainClass.set("org.openstreetmap.josm.plugins.wayheatmaptracer.v022.V022FixtureDescriptionTool")
    args("--output", layout.buildDirectory.file("v022/synthetic/manifest.json").get().asFile.absolutePath)
    outputs.file(layout.buildDirectory.file("v022/synthetic/manifest.json"))
}

tasks.register<JavaExec>("v022PublicGuiSmoke") {
    group = "verification"
    description = "Runs the public analytic A, B or Legacy-then-B fixture through the real JOSM GUI"
    val candidateJar = providers.gradleProperty("publicCandidateJar").orNull?.let { file(it) }
    if (candidateJar == null) {
        dependsOn(tasks.jar)
        classpath = sourceSets["tools"].runtimeClasspath
    } else {
        require(candidateJar.isFile) { "publicCandidateJar must name an existing candidate jar" }
        // The smoke harness and plugin are both in the package being qualified.
        classpath = files(candidateJar) + configurations["toolsRuntimeClasspath"] + configurations["runtimeClasspath"]
    }
    mainClass.set("org.openstreetmap.josm.plugins.wayheatmaptracer.PublicGuiSmokeMain")
    // JOSM 19555 checks these exports during GUI startup and opens a blocking
    // sanity dialog when its Java process lacks them.
    jvmArgs(
        "--add-exports=java.base/sun.security.action=ALL-UNNAMED",
        "--add-exports=java.desktop/com.sun.imageio.plugins.jpeg=ALL-UNNAMED",
        "--add-exports=java.desktop/com.sun.imageio.spi=ALL-UNNAMED",
    )
    val engine = providers.gradleProperty("publicGuiEngine").getOrElse("PROBABILISTIC")
    require(engine in listOf("PROBABILISTIC", "LEGACY_THEN_B", "CORRIDOR_AWARE", "LEGACY_V02")) { "Unsupported public GUI engine" }
    systemProperty("wayheatmaptracer.guiSmoke.engine", engine)
    val guiMode=providers.gradleProperty("publicGuiAlignmentMode").getOrElse("PRECISE_SHAPE")
    val guiOrder=providers.gradleProperty("publicGuiRefinementOrder").getOrElse("A_B")
    require(guiMode in listOf("PRECISE_SHAPE","MOVE_EXISTING_NODES")) { "Unsupported public GUI alignment mode" }
    require(guiOrder in listOf("A_B","B_A","INTERVAL","VISIBLE_B_A","VISIBLE_B_A_STABLE","MOVE_TO_PRECISE")) { "Unsupported public GUI refinement order" }
    require(guiOrder!="MOVE_TO_PRECISE" || engine=="LEGACY_V02" && guiMode=="MOVE_EXISTING_NODES") {
        "MOVE_TO_PRECISE requires the Legacy Move root"
    }
    systemProperty("wayheatmaptracer.guiSmoke.alignmentMode",guiMode)
    systemProperty("wayheatmaptracer.guiSmoke.refinementOrder",guiOrder)
    val root = layout.buildDirectory.dir(if(guiOrder=="MOVE_TO_PRECISE") "reports/public-gui-smoke-move-to-precise" else if(guiOrder=="VISIBLE_B_A_STABLE") "reports/public-gui-smoke-visible-stable-b-move" else if(guiOrder=="VISIBLE_B_A") "reports/public-gui-smoke-visible-b-move" else if(guiOrder=="INTERVAL") "reports/public-gui-smoke-native-interval" else when (engine) {
        "PROBABILISTIC" -> if(guiMode=="MOVE_EXISTING_NODES") "reports/public-gui-smoke-native-b-move" else "reports/public-gui-smoke-migrate-b"
        "LEGACY_THEN_B" -> "reports/public-gui-smoke-migrate-sequential"
        "LEGACY_V02" -> "reports/public-gui-smoke-stepwise-${if(guiMode=="PRECISE_SHAPE") "precise" else "move"}-${if(guiOrder=="A_B") "a-b" else "b-a"}"
        else -> if(guiMode=="PRECISE_SHAPE") "reports/public-gui-smoke-native-a-precise" else "reports/public-gui-smoke-migrate-a"
    })
    doFirst {
        root.get().asFile.mkdirs()
        root.get().file("isolated-home").asFile.mkdirs()
    }
    systemProperty("user.home", root.get().file("isolated-home").asFile.absolutePath)
    systemProperty("josm.home", root.get().file("isolated-home").asFile.absolutePath)
    systemProperty("josm.pref", root.get().file("isolated-home/preferences").asFile.absolutePath)
    systemProperty("josm.userdata", root.get().file("isolated-home/userdata").asFile.absolutePath)
    systemProperty("josm.cache", root.get().file("isolated-home/cache").asFile.absolutePath)
    val smokeJar = candidateJar ?: tasks.jar.get().archiveFile.get().asFile
    args(root.get().file("summary.json").asFile.absolutePath, smokeJar.absolutePath)
}

// This verifier is compiled and run against the supplied candidate, even when the
// checkout's main classes or a stale locally built plugin happen to exist.
val missingHighwayCandidate = providers.gradleProperty("publicCandidateJar")
val missingHighwayCandidateFiles = files(missingHighwayCandidate.map { file(it) })
val missingHighwaySmokeClasses = layout.buildDirectory.dir("classes/java/missingHighwayGuiSmoke")
val compileMissingHighwayGuiSmoke by tasks.registering(JavaCompile::class) {
    source(file("src/tools/java/org/openstreetmap/josm/plugins/wayheatmaptracer/MissingHighwayGuiSmokeMain.java"))
    classpath = missingHighwayCandidateFiles + configurations["toolsRuntimeClasspath"] + configurations["runtimeClasspath"]
    destinationDirectory.set(missingHighwaySmokeClasses)
    options.release.set(17)
    doFirst {
        require(missingHighwayCandidate.orNull?.let { file(it).isFile } == true) {
            "publicCandidateJar must name the existing public-validated plugin JAR"
        }
        require(josm19555HostFiles != null) { "josm19555HostJar must name the pinned JOSM 19555 host JAR" }
    }
}

tasks.register<JavaExec>("missingHighwayGuiSmoke") {
    group = "verification"
    description = "Qualifies Missing Highway Review on the exact public-validated JAR in headed JOSM 19555"
    dependsOn(compileMissingHighwayGuiSmoke)
    classpath = files(missingHighwaySmokeClasses) + compileMissingHighwayGuiSmoke.get().classpath
    mainClass.set("org.openstreetmap.josm.plugins.wayheatmaptracer.MissingHighwayGuiSmokeMain")
    jvmArgs(
        "--add-exports=java.base/sun.security.action=ALL-UNNAMED",
        "--add-exports=java.desktop/com.sun.imageio.plugins.jpeg=ALL-UNNAMED",
        "--add-exports=java.desktop/com.sun.imageio.spi=ALL-UNNAMED",
    )
    val receipt = layout.buildDirectory.file("reports/missing-highway-gui-smoke/summary.json")
    doFirst {
        val candidate = file(missingHighwayCandidate.get())
        val host = josm19555HostFiles!!.singleFile
        val hostReceipt = host.resolveSibling("host-runtime.json")
        require(hostReceipt.isFile) { "Pinned host-runtime.json must be beside the supplied JOSM host JAR" }
        args(receipt.get().asFile.absolutePath, candidate.absolutePath, host.absolutePath, hostReceipt.absolutePath)
    }
}

tasks.jar {
    archiveBaseName.set("wayheatmaptracer")
    archiveVersion.set("")
    from("LICENSE") { into("META-INF") }
    manifest {
        attributes(
            "Manifest-Version" to "1.0",
            "Author" to "Petr Holub",
            "License" to "GPL-2.0-or-later",
            "Plugin-Link" to "https://github.com/holubp/josm-wayheatmaptracer/tree/v${project.version}#readme",
            "Plugin-Icon" to "images/wayheatmaptracer.svg",
            "Plugin-Date" to providers.gradleProperty("pluginDate").get(),
            "Plugin-Minimum-Java-Version" to java.targetCompatibility.majorVersion,
            "Plugin-Canloadatruntime" to "false",
            "Plugin-Class" to providers.gradleProperty("pluginClass").get(),
            "Plugin-Description" to providers.gradleProperty("pluginDescription").get(),
            "Plugin-Version" to providers.gradleProperty("version").get(),
            "Plugin-Mainversion" to providers.gradleProperty("josmVersion").get(),
            "Implementation-Title" to "WayHeatmapTracer",
            "Implementation-Version" to providers.gradleProperty("version").get()
        )
    }
}

tasks.register<JavaExec>("v022ProbabilisticBenchmark") {
    group = "verification"
    description = "Runs the local v0.22 probabilistic benchmark from an explicit manifest"
    classpath = sourceSets["tools"].runtimeClasspath
    mainClass.set("org.openstreetmap.josm.plugins.wayheatmaptracer.v022.V022ProbabilisticBenchmarkTool")
    val manifest = providers.gradleProperty("v022BenchmarkManifest")
    doFirst {
        if (!manifest.isPresent || manifest.get().isBlank()) {
            throw GradleException("v022ProbabilisticBenchmark requires -Pv022BenchmarkManifest=<local path>")
        }
    }
    args("--manifest", manifest.orNull ?: "")
}

tasks.register<JavaExec>("legacyNormalPerformance") {
    group = "verification"
    description = "Runs one public synthetic Legacy normal-policy performance fork"
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.hybrid.LegacyWideSecantPerformanceMain")
    jvmArgs("-Xmx512m")
    val fork = providers.gradleProperty("legacyNormalPerformanceFork")
    val output = providers.gradleProperty("legacyNormalPerformanceOutput")
    val trackerPolicy = providers.gradleProperty("legacyTrackerPerformancePolicy")
    val preflight = providers.gradleProperty("legacyNormalPerformancePreflight")
        .map { it.toBooleanStrict() }.orElse(false)
    inputs.property("fork", fork.orElse("missing"))
    inputs.property("output", output.orElse("missing"))
    inputs.property("trackerPolicy", trackerPolicy.orElse("normal-policy-comparison"))
    inputs.property("preflight", preflight)
    doFirst {
        val outputPath = output.orNull?.takeIf { it.isNotBlank() }
            ?: throw GradleException("legacyNormalPerformance requires -PlegacyNormalPerformanceOutput=<new directory>")
        if (preflight.get()) {
            args("--preflight", file(outputPath).absolutePath)
        } else {
            val forkValue = fork.orNull?.toIntOrNull()
                ?: throw GradleException("legacyNormalPerformance requires -PlegacyNormalPerformanceFork=0|1|2")
            require(forkValue in 0..2) { "legacyNormalPerformanceFork must be 0, 1, or 2" }
            args("--fork", forkValue.toString(), file(outputPath).absolutePath)
        }
        if (trackerPolicy.isPresent) args("--tracker-policy", trackerPolicy.get())
    }
}
