plugins {
    application
}

val mcpl = providers.gradleProperty("mcpl").get()

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(providers.gradleProperty("jdk").getOrElse("21").toInt())
    }
}

dependencies {
    implementation("org.geysermc.mcprotocollib:protocol:$mcpl")
    runtimeOnly("org.slf4j:slf4j-nop:2.0.9")
}

application {
    mainClass = "multipapercloud.testclient.Main"
}

// one install folder per MCProtocolLib release
tasks.named<Sync>("installDist") {
    destinationDir = layout.buildDirectory.dir("install/mcpl-$mcpl").get().asFile
}
