plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(21) }

dependencies {
    api(libs.bedrock.common)
    api(libs.bedrock.codec)
    api(libs.bedrock.connection)
    api(libs.kotlinx.coroutines.core)
    api(libs.minecraft.auth)
    implementation(libs.jose4j)
    implementation(libs.gson)
    testImplementation(libs.kotlin.test)
}

tasks.test { useJUnitPlatform() }
