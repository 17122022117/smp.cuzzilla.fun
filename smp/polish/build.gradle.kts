// smp-polish: the smp.cuzzilla.fun server polish plugin (chat, /flair, /stats, milestones, day counter).
plugins {
    java
    jacoco
}

group = "fun.cuzzilla.smp"
version = "1.0.0"

java { toolchain { languageVersion = JavaLanguageVersion.of(25) } }

repositories {
    // PaperMC first (its maven-public also proxies Central): asking Central for Paper artifacts it doesn't have got CI
    // rate-limited (429, 2026-12-10)
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.extendedclip.com/releases/") { content { includeGroup("me.clip") } }
    mavenCentral()
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.273-stable")
    compileOnly("me.clip:placeholderapi:2.12.3")
    compileOnly("xyz.jpenilla:squaremap-api:1.4.4")                      // Signal Drops pin on the web map (optional)
    // the plot server's WorldEdit engine (PlotWorldEdit; docs/PLOTWORLD-PLAN.md): the same version docker-compose.yml pins
    compileOnly("com.fastasyncworldedit:FastAsyncWorldEdit-Core:2.16.3") { isTransitive = false }
    compileOnly("com.fastasyncworldedit:FastAsyncWorldEdit-Bukkit:2.16.3") { isTransitive = false }
    testImplementation("io.papermc.paper:paper-api:26.3.build.273-stable") // MiniMessage + YAML for the config test
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Cars (docs/CARS-PLAN.md): the physics core and the netcode are pure-Java source roots outside the plugin. The
// plugin compiles the same sources the browser client does (client/apply_smp.py copies them into the client build), so
// the server simulates and speaks exactly what the driver's client does. Their tests run here too.
sourceSets {
    main { java.srcDir("../../cars/physics/src/main/java"); java.srcDir("../../cars/net/src/main/java") }
    // cars/check: the determinism checker the browser client runs too (client/test/qol/test_car_determinism.py compares)
    test {
        java.srcDir("../../cars/physics/src/test/java"); java.srcDir("../../cars/net/src/test/java")
        java.srcDir("../../cars/check/src/main/java"); java.srcDir("../../cars/check/src/test/java")
    }
}

// Test classes run side by side (one JVM each): one at a time took ~29 min, most of it the cars physics and netcode
// simulators. -PtestForks=1 for a quiet machine-independent run (timing work).
val testForks = (findProperty("testForks") as String?)?.toInt() ?: (if (System.getenv("CI") != null) Runtime.getRuntime().availableProcessors() else Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
tasks.withType<Test>().configureEach {
    maxParallelForks = testForks
    // read through a provider: with the configuration cache on, a changed path must not run with the old one
    providers.environmentVariable("SMP_CARS_GEOMETRY").orNull?.let { environment("SMP_CARS_GEOMETRY", it) }
    // What the tests read outside this module. Gradle must know it: otherwise a green run stays "up to date" when only the
    // car shapes or a track changed, and says BUILD SUCCESSFUL without having tested them. The shapes: the environment's
    // file and every place the tests look (upwards from here); whether there is one counts too.
    val shapes = listOfNotNull(providers.environmentVariable("SMP_CARS_GEOMETRY").orNull?.let { File(it) }) +
        generateSequence(projectDir) { it.parentFile }.map { it.resolve("smp/private/cars-geometry.json") }
    inputs.files(shapes).withPropertyName("carShapes").withPathSensitivity(PathSensitivity.NONE)
    inputs.files(fileTree("../../race"), fileTree("../config"), "../../client/cars/smp-cars.zip")
        .withPropertyName("filesReadByTests").withPathSensitivity(PathSensitivity.RELATIVE)
    // Coverage is only judged for core/ (below). Counting inside the car physics too made every drive in the tests 2 to 4 times slower.
    extensions.configure<JacocoTaskExtension> { includes = listOf("fun.cuzzilla.smp.polish.core.*") }
}
tasks.test {
    useJUnitPlatform()
    systemProperty("shops.measure", System.getProperty("shops.measure") ?: "false")   // ShopFilesTest's write timing
    listOf("drift.map", "drift.all", "drift.cars", "drift.seeds", "drift.aims", "drift.threads").forEach { k -> System.getProperty(k)?.let { systemProperty(k, it) } }   // DriftMapTest, DriftPointsTest: which maps and cars
    systemProperty("race.record", System.getProperty("race.record") ?: "false")   // true: TrackLapTest writes race/tracks/*.ref.json
    finalizedBy(tasks.jacocoTestReport)
}

// Coverage gate (docs/QOL-PLAN.md): the pure decision logic in core/ must stay >= 90% line-covered.
val coreOnly = { t: JacocoReportBase -> t.classDirectories.setFrom(files(t.classDirectories.files.map {
    fileTree(it) { include("fun/cuzzilla/smp/polish/core/**") } })) }
tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports { html.required = true; xml.required = true }
    coreOnly(this)
}
tasks.jacocoTestCoverageVerification {
    dependsOn(tasks.test)
    coreOnly(this)
    violationRules { rule { limit { counter = "LINE"; minimum = "0.90".toBigDecimal() } } }
}
tasks.check { dependsOn(tasks.jacocoTestCoverageVerification) }

// The cars netcode simulator on other draws of jitter and loss (docs/CARS-PLAN.md § Netcode, "Seeds"): `test` runs
// draw 0, `check` adds draws 1 and 2, `carsNetSweep` runs 1 to 9 (slow; before changing a bar or the netcode).
val carsNetSeeds = (1..9).map { n ->
    tasks.register<Test>("carsNetSeed$n") {
        group = "verification"
        description = "The cars netcode simulator tests with -Dcars.seed=$n"
        testClassesDirs = sourceSets.test.get().output.classesDirs
        classpath = sourceSets.test.get().runtimeClasspath
        useJUnitPlatform()
        filter { includeTestsMatching("fun.cuzzilla.smp.cars.net.NetSim*") }
        systemProperty("cars.seed", n)
        shouldRunAfter(tasks.test)
    }
}
tasks.check { dependsOn(carsNetSeeds[0], carsNetSeeds[1]) }
tasks.register("carsNetSweep") {
    group = "verification"
    description = "The cars netcode simulator tests on draws 1 to 9"
    dependsOn(carsNetSeeds)
}
tasks.processResources {
    val v = project.version.toString()      // (read now: the configuration cache allows no `project` while a task runs)
    inputs.property("version", v)
    filesMatching("paper-plugin.yml") { expand("version" to v) }
}
tasks.jar { archiveFileName = "smp-polish.jar" }

// name every deprecated API use (26.x renames things often; we want to see it at build time)
tasks.withType<JavaCompile>().configureEach { options.compilerArgs.add("-Xlint:deprecation") }
