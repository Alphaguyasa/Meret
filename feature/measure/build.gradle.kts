plugins {
    alias(libs.plugins.meret.android.feature)
}

android {
    namespace = "et.alpha.meret.feature.measure"
}

dependencies {
    // The saved plots, and whether a recording is running, for walking a boundary.
    implementation(project(":core:data"))

    // The export reaches other apps through a FileProvider URI.
    implementation(libs.androidx.core.ktx)

    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
