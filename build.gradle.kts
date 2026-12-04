plugins {
    `java-library`
}

group = "souhi.transport"
version = "1.0.0"

repositories {
    mavenCentral()
    maven("https://repo.opencollab.dev/maven-releases")
    maven("https://repo.opencollab.dev/maven-snapshots")
}

val nukkit = "cn.nukkit:nukkit:1.0-SNAPSHOT"
val lombok = "org.projectlombok:lombok:1.18.34"

dependencies {
    compileOnly(nukkit)
    compileOnly(lombok)
    annotationProcessor(lombok)

    // Tests need Nukkit's transitive Netty/Lombok-free runtime; the plugin jar itself bundles nothing.
    testImplementation(nukkit)
    testCompileOnly(lombok)
    testAnnotationProcessor(lombok)
    testImplementation(platform("org.junit:junit-bom:5.10.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

tasks {
    compileJava {
        options.encoding = "UTF-8"
    }

    test {
        useJUnitPlatform()
    }
}
