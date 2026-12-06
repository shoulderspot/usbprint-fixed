plugins { id("org.jetbrains.kotlin.jvm") }

kotlin { jvmToolchain(17) }

// Protocol + editing self-tests against a simulated Xerox-style IPP-USB printer:  gradle :core:selfTest
val outDir = layout.buildDirectory.dir("selftest").get().asFile.path
val protocolTest = tasks.register<JavaExec>("protocolTest") {
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.usbprint.core.SelfTestKt")
    args(outDir)
}
val editingTest = tasks.register<JavaExec>("editingTest") {
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.usbprint.core.EditingTestKt")
    args(outDir)
}
tasks.register("selfTest") { dependsOn(protocolTest, editingTest) }
