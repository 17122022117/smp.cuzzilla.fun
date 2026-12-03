// smp-polish: the smp.cuzzilla.fun server polish plugin (chat, /flair, /stats, milestones, day counter).
plugins { java }

group = "fun.cuzzilla.smp"
version = "1.0.0"

java { toolchain { languageVersion = JavaLanguageVersion.of(25) } }

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.extendedclip.com/releases/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.273-stable")
    compileOnly("me.clip:placeholderapi:2.12.3")
    testImplementation("io.papermc.paper:paper-api:26.3.build.273-stable") // MiniMessage + YAML for the config test
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test { useJUnitPlatform() }
tasks.processResources { filesMatching("paper-plugin.yml") { expand("version" to project.version) } }
tasks.jar { archiveFileName = "smp-polish.jar" }
