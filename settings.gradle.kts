pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // JitPack solo se usa con -Pstreamdeck.rootencoder=true
        maven("https://jitpack.io") { content { includeGroup("com.github.pedroSG94.RootEncoder") } }
    }
}
rootProject.name = "StreamDeckDroid"
include(":app", ":core-media", ":core-chat", ":core-accounts", ":feature-studio", ":feature-overlays")
