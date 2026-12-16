// Headless test client of the M11b port tests (a copy of cloud/installer/test/mc-client with the MCProtocolLib
// release chosen per Minecraft line: -Pmcpl=<version>). Not part of any build or release.
rootProject.name = "mc-client"

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
        maven("https://repo.opencollab.dev/maven-releases/") {
            content { includeGroupByRegex("org\\.geysermc.*|org\\.cloudburstmc.*|com\\.nukkitx.*|net\\.raphimc.*") }
        }
        // older MCProtocolLib releases (1.20.6) take mcauthlib from JitPack
        maven("https://jitpack.io") { content { includeGroup("com.github.GeyserMC") } }
        maven("https://repo.opencollab.dev/maven-snapshots/") {
            content { includeGroupByRegex("org\\.geysermc.*|org\\.cloudburstmc.*|com\\.nukkitx.*|net\\.raphimc.*") }
        }
    }
}
