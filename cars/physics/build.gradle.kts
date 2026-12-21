// cars-physics: the shared driving-physics core (docs/CARS-PLAN.md). Pure Java, no Minecraft/Bukkit classes, compiled
// into smp-polish (server: authority + validation) and into the webcraft client overlay (driver prediction).
// Build/test: smp/polish/gradlew -p cars/physics test   (smp-polish's own `./gradlew test` runs these tests too)
plugins {
    java
}

group = "fun.cuzzilla.smp"
version = "1.0.0"

// Java 17 bytecode level: TeaVM compiles these sources for the browser client.
java { toolchain { languageVersion = JavaLanguageVersion.of(25) } }
tasks.withType<JavaCompile>().configureEach { options.release = 17 }

repositories {
    maven("https://repo.papermc.io/repository/maven-public/")   // proxies Central (see smp/polish)
    mavenCentral()
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test { useJUnitPlatform() }

// Tuning aid: ./gradlew -p cars/physics trajectory --args="corner 400" > corner.csv
tasks.register<JavaExec>("trajectory") {
    classpath = sourceSets["main"].runtimeClasspath
    mainClass = "fun.cuzzilla.smp.cars.physics.Trajectory"
}
