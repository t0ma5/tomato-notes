pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // JitPack builds artifacts from GitHub on demand, so only the groups that really come from it may resolve there.
        // Exact groups, not a com.github.* pattern: Glide uses that prefix on Maven Central.
        maven {
            setUrl("https://jitpack.io")
            content {
                includeGroup("com.github.tibbi")
                includeGroup("com.github.tibbi.reprint")
                includeGroup("com.github.aritraroy")
                includeGroup("com.github.aritraroy.patternLockView")
                includeGroup("com.github.naveensingh")
                includeGroup("com.github.SimpleMobileTools")
            }
        }
    }
}
rootProject.name = "tomato-notes"
include(":app")

// Commons is vendored in Simple-Commons/ (upstream eceb48949 plus our edits). Never pulled from JitPack.
includeBuild("Simple-Commons") {
    dependencySubstitution {
        substitute(module("com.github.SimpleMobileTools:Simple-Commons")).using(project(":commons"))
    }
}
