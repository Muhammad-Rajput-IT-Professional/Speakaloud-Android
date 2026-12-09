plugins {
    id("com.android.application") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.2.21" apply false
}

// Keep generated files out of cloud-sync locks on Windows.
layout.buildDirectory.set(
    File(File(gradle.gradleUserHomeDir, "speakaloud-build"), rootDir.absolutePath.hashCode().toUInt().toString(16))
)
subprojects {
    layout.buildDirectory.set(rootProject.layout.buildDirectory.dir(name))
}
