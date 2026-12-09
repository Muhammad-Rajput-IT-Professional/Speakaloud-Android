plugins {
    id("com.android.application") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.2.21" apply false
}

// Android's test tasks require source/build paths on the same Windows drive.
val externalBuild = File(File(gradle.gradleUserHomeDir, "speakaloud-build"),
    rootDir.absolutePath.hashCode().toUInt().toString(16))
if (externalBuild.toPath().root == rootDir.toPath().root) {
    layout.buildDirectory.set(externalBuild)
    subprojects {
        layout.buildDirectory.set(rootProject.layout.buildDirectory.dir(name))
    }
}
