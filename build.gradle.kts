plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    `maven-publish`
}

group = "org.cikit"
version = "2.5.0.36"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(8))
    }
}

kotlin {
    jvmToolchain(8)
}

repositories {
    mavenCentral()
}

sourceSets {
    create("launcher") {
        java {
            srcDir("launcher")
        }
    }
    create("examples") {
        kotlin {
            srcDir("examples")
        }
    }
}

configurations {
    named("examplesImplementation") {
        extendsFrom(implementation.get())
    }
}

fun DependencyHandler.examplesImplementation(dependencyNotation: Any): Dependency? =
        add("examplesImplementation", dependencyNotation)

val main = sourceSets.getByName("main")
val launcher = sourceSets.getByName("launcher")
val examples = sourceSets.getByName("examples")

dependencies {
    implementation(kotlin("stdlib"))
    implementation("org.jetbrains.kotlin:kotlin-build-tools-api:2.4.20")
    implementation("com.github.ajalt.mordant:mordant-jvm:3.+") {
        exclude(group = "com.github.ajalt.mordant", module = "mordant-jvm-graal-ffi-jvm")
    }
    runtimeOnly("net.java.dev.jna:jna:5.15.0")

    testImplementation("org.apache.bcel:bcel:6.+")
    testImplementation("com.willowtreeapps.assertk:assertk-jvm:latest.release")
    testImplementation("org.junit.jupiter:junit-jupiter:5.+")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.+")

    examplesImplementation(main.runtimeClasspath)
    examplesImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.+")
    examplesImplementation("org.apache.commons:commons-compress:1.+")
    examplesImplementation("commons-codec:commons-codec:1.23.0")
    examplesImplementation("org.eclipse.jdt:ecj:3.33.0")
    examplesImplementation("com.pi4j:pi4j-core:1.2")
    examplesImplementation("org.bouncycastle:bcpkix-jdk18on:1.+")
    examplesImplementation("io.vertx:vertx-core:5.+")
    examplesImplementation("com.github.ajalt.clikt:clikt-jvm:5.+")
    examplesImplementation("org.apache.james:apache-mime4j-core:latest.release")
    examplesImplementation("de.erichseifert.vectorgraphics2d:VectorGraphics2D:0.+")
    examplesImplementation("com.ashampoo:kim:0.+")
}

dependencyLocking {
    lockAllConfigurations()
}

val kotlinSourcesJar = tasks.getByName("kotlinSourcesJar")

val dokkaJar = tasks.register<Jar>("dokkaJar") {
    group = JavaBasePlugin.DOCUMENTATION_GROUP
    description = "Assembles fake Kotlin docs"
    archiveClassifier.set("javadoc")
}

val mainJar = tasks.named<Jar>("jar")

tasks.jar {
    dependsOn("generatePomFileForMavenJavaPublication")
    into("META-INF/maven/${project.group}/${project.name}") {
        from(layout.buildDirectory.dir("publications/mavenJava")) {
            include("pom-default.xml")
        }
        rename(".*", "pom.xml")
    }
    manifest {
        attributes["Implementation-Title"] = "kotlin_script"
        attributes["Implementation-Version"] = archiveVersion
        attributes["Implementation-Vendor"] = "cikit.org"
    }
}

tasks.test {
    useJUnitPlatform()
}

tasks.register<JavaExec>("updateMainSources") {
    group = "Execution"
    description = "update sources with dependency information"
    classpath = examples.runtimeClasspath
    mainClass = "InstallKt"
    val compilerClassPath = configurations.kotlinCompilerClasspath.get()
        .resolvedConfiguration
        .resolvedArtifacts
        .filterNot { it.moduleVersion.id.name == "kotlin-stdlib-common" }
    args = listOf(
        "update-main-sources",
        "--kotlin-script-version",
        version.toString(),
        "--kotlin-compiler-dependencies",
        compilerClassPath.joinToString(" ") { a ->
            "${a.moduleVersion.id.group}:${a.moduleVersion.id.name}:" +
                    "${a.moduleVersion.id.version}:" + when (a.classifier) {
                null -> ""
                else -> a.classifier
            } + when (a.type) {
                "jar" -> ""
                else -> "@${a.type}"
            }
        },
        "--kotlin-compiler-class-path",
        compilerClassPath.joinToString(":") { it.file.absolutePath },
        sourceSets.main.get().kotlin.files.first {
            it.invariantSeparatorsPath.endsWith("/kotlin_script/KotlinScript.kt")
        }.path
    )
}

tasks.register<JavaExec>("updateLauncherSources") {
    group = "Execution"
    description = "update sources with dependency information"
    classpath = examples.runtimeClasspath
    mainClass = "InstallKt"
    val classPath = configurations.runtimeClasspath.get()
        .resolvedConfiguration
        .resolvedArtifacts
        .filterNot {
            it.moduleVersion.id.name.startsWith("kotlin-stdlib-") ||
                    it.moduleVersion.id.name == "annotations"
        }
        .toSet()
    args = listOf(
        "update-launcher-sources",
        "--kotlin-script-version",
        version.toString(),
        "--kotlin-script-dependencies",
        classPath.joinToString(" ") { a ->
            "${a.moduleVersion.id.group}:${a.moduleVersion.id.name}:" +
                    "${a.moduleVersion.id.version}:" + when (a.classifier) {
                null -> ""
                else -> a.classifier
            } + when (a.type) {
                "jar" -> ""
                else -> "@${a.type}"
            }
        },
        "--kotlin-script-class-path",
        classPath.joinToString(":") { it.file.absolutePath },
        launcher.java.files.first {
            it.invariantSeparatorsPath.endsWith("/kotlin_script/Launcher.java")
        }.path
    )
}

tasks.register<JavaExec>("installMainJar") {
    dependsOn(mainJar, dokkaJar, kotlinSourcesJar)
    javaLauncher = javaToolchains.launcherFor {
        languageVersion = JavaLanguageVersion.of(11)
    }.get()
    group = "Execution"
    description = "install kotlin_script to local repository"
    classpath = examples.runtimeClasspath
    mainClass = "InstallKt"
    args = listOf(
        "install-main-jar",
        mainJar.get().outputs.files.singleFile.toString()
    )
}

publishing {
    repositories {
        maven {
            name = "maven-central-cikit"
            url = uri("https://oss.sonatype.org/service/local/staging/deploy/maven2")
        }
    }
    publications {
        create<MavenPublication>("mavenJava") {
            from(components["java"])
            artifact(kotlinSourcesJar)
            artifact(dokkaJar)
            versionMapping {
                usage("java-runtime") {
                    fromResolutionResult()
                }
            }
            pom {
                name = "kotlin_script"
                description = "Lightweight build system for kotlin/jvm"
                url = "https://github.com/b8b/kotlin_script"
                licenses {
                    license {
                        name = "The Apache License, Version 2.0"
                        url = "http://www.apache.org/licenses/LICENSE-2.0.txt"
                    }
                }
                developers {
                    developer {
                        id.set("b8b@cikit.org")
                        name.set("b8b@cikit.org")
                        email.set("b8b@cikit.org")
                    }
                }
                scm {
                    connection = "scm:git:https://github.com/b8b/kotlin_script.git"
                    developerConnection = "scm:git:ssh://github.com/b8b/kotlin_script.git"
                    url = "https://github.com/b8b/kotlin_script.git"
                }
            }
        }
    }
}
