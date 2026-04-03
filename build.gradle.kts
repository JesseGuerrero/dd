plugins {
    java
    application
}

application {
    group = "soundeffects"
    version = "1.0.0"
    mainClass.set("soundeffects.Main")
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(24)
}

repositories {
    mavenLocal()
    mavenCentral()
    maven("https://gitlab.com/api/v4/projects/42379000/packages/maven")
}

dependencies {
    implementation("rs.darkan:core:2.0.5")
    implementation("com.google.code.gson:gson:2.12.1")
    implementation("com.google.guava:guava:33.4.0-jre")
}
