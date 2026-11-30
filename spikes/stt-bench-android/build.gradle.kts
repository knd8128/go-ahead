// The Kotlin plugin is named only to pin the Kotlin version AGP 9's built-in Kotlin uses:
// ML Kit GenAI 1.0.0-alpha2 needs Kotlin >= 2.3, and AGP alone defaults to 2.2.10.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
