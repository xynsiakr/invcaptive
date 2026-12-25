import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.3.20"
}

group = "xyz.xynsia"
version = "1.1.5"

repositories {
    mavenCentral()
    maven { url = uri("https://repo.papermc.io/repository/maven-public/") }
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.277-stable")
    implementation(kotlin("stdlib"))
    testImplementation("org.mockbukkit.mockbukkit:mockbukkit-v26.3:4.134.1")
    testImplementation("io.papermc.paper:paper-api:26.3.build.277-stable")
    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    jvmToolchain(25)
    compilerOptions.jvmTarget.set(JvmTarget.JVM_25)
}


tasks.jar {
    archiveFileName.set("InvCaptive-${project.version}-kotlin.jar")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) })
}

tasks.test {
    useJUnitPlatform()
    doLast {
        fileTree(layout.buildDirectory.dir("test-results/test")) { include("TEST-*.xml") }.forEach {
            if (it.readText().contains("<skipped")) {
                throw GradleException("Skipped/aborted regression tests are not a passing verification: " + it.name)
            }
        }
    }
}
