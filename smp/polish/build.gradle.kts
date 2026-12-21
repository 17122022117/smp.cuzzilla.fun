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
    testImplementation("io.papermc.paper:paper-api:26.3.build.273-stable") // MiniMessage + YAML for the config test
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Cars netcode (docs/CARS-PLAN.md § Netcode): the pure-Java protocol + session code shared with the browser client
// lives outside the plugin (client/apply_smp.py copies the same sources into the client build).
sourceSets {
    main { java.srcDir("../../cars/net/src/main/java") }
    test { java.srcDir("../../cars/net/src/test/java") }
}

tasks.test {
    useJUnitPlatform()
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
tasks.processResources { filesMatching("paper-plugin.yml") { expand("version" to project.version) } }
tasks.jar { archiveFileName = "smp-polish.jar" }

// name every deprecated API use (26.x renames things often; we want to see it at build time)
tasks.withType<JavaCompile>().configureEach { options.compilerArgs.add("-Xlint:deprecation") }
