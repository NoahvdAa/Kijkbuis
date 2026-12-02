plugins {
    java
}

group = "nl.noahvanderaa.kijkbuis"
version = "1.0.0"

repositories {
    mavenCentral()
}

dependencies {
    // Kijkbuis provides the API when it loads the plugin
    compileOnly(project(":api"))
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

tasks.processResources {
    // Fills in the version in kijkbuis-plugin.json, and the Kijkbuis version it's made for: the major and minor version
    // of the API it's built against, so 1.0 for 1.0.0-SNAPSHOT
    val version = project.version.toString()
    val apiVersion = Regex("^\\d+\\.\\d+").find(providers.gradleProperty("kijkbuisVersion").get())!!.value
    inputs.property("version", version)
    inputs.property("apiVersion", apiVersion)
    filesMatching("kijkbuis-plugin.json") {
        expand("version" to version, "apiVersion" to apiVersion)
    }
}
