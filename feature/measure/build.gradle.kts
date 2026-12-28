plugins {
    alias(libs.plugins.meret.android.feature)
}

android {
    namespace = "et.alpha.meret.feature.measure"
}

dependencies {
    // Whether a recording is running, for measuring by walking the boundary.
    implementation(project(":core:data"))
}
