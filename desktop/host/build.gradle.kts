plugins { kotlin("jvm") }

// Java 21: the calls into Windows use its java.lang.foreign.
kotlin { jvmToolchain(21) }

dependencies {
    api(project(":core"))
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    jvmArgs("--enable-preview", "--enable-native-access=ALL-UNNAMED")
    inputs.files(fileTree(rootDir.resolve("../session-core")) { include("dist/*.cjs", "test/*.ts") })
        .withPropertyName("sessionCore").withPathSensitivity(PathSensitivity.RELATIVE)
}
