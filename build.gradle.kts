// GenEvents - build riêng. Cần GenCore và GenClans API trong maven local (publishToMavenLocal ở 2 thư mục đó).
plugins {
    `java-library`
    `maven-publish`
}

group = "com.dex"
version = "0.1.0"

repositories {
    mavenLocal()
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.extendedclip.com/content/repositories/placeholderapi/")
    maven("https://jitpack.io")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
}

val paperApi = "io.papermc.paper:paper-api:1.21.11-R0.1-SNAPSHOT"

dependencies {
    compileOnly(paperApi)
    // GenClans API (clans, allies) and GenCore API (menu tabs, week, income boosts)
    compileOnly("com.dex:genclans-api:0.1.0")
    compileOnly("com.dex:gencore:0.2.0")
    compileOnly("com.github.MilkBowl:VaultAPI:1.7") { isTransitive = false }
    compileOnly("me.clip:placeholderapi:2.11.6")

    testImplementation(paperApi)
    testImplementation("com.dex:genclans-api:0.1.0")
    testImplementation("com.dex:gencore:0.2.0")
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.processResources {
    val props = mapOf("version" to project.version)
    inputs.properties(props)
    filteringCharset = "UTF-8"
    filesMatching("plugin.yml") {
        expand(props)
    }
}

tasks.jar {
    archiveFileName.set("GenEvents-${project.version}.jar")
}

tasks.test {
    useJUnitPlatform()
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            artifactId = "genevents"
            from(components["java"])
        }
    }
}
