plugins { kotlin("jvm") version "2.2.20"; application }
dependencies {
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
kotlin { jvmToolchain(17) }
application { mainClass.set("MainKt") }
