// smp-return: Velocity plugin that pulls players out of the limbo (waiting room) as soon as the smp is back.
plugins { java }

group = "fun.cuzzilla.smp"
version = "1.0.0"

java { toolchain { languageVersion = JavaLanguageVersion.of(25) } }

repositories {
    maven("https://repo.papermc.io/repository/maven-public/")   // first: Central rate-limits misses (CI 429, 2026-12-10)
    mavenCentral()
}

dependencies {
    compileOnly("com.velocitypowered:velocity-api:4.3.1")
    annotationProcessor("com.velocitypowered:velocity-api:4.3.1")
    testImplementation("com.velocitypowered:velocity-api:4.3.1")
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test { useJUnitPlatform() }
tasks.jar { archiveFileName = "smp-return.jar" }
