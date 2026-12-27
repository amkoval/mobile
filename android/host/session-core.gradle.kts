// Copies what was built in ../session-core, and is not in Git, into the assets of a module. The names are in
// extra["sessionCore"]; the module adds build/session-core-assets to its assets.
val names = (extra["sessionCore"] as String).split(" ")

val sessionCore = tasks.register("sessionCore") {
    val built = names.map { rootProject.file("../session-core/dist/$it") }
    val assets = layout.buildDirectory.dir("session-core-assets/session-core")
    inputs.files(built)
    outputs.dir(assets)
    doLast {
        val missing = built.filterNot { it.isFile }.map { it.name }
        if (missing.isNotEmpty()) throw GradleException("session-core/dist lacks $missing: run `pnpm install --frozen-lockfile` and `pnpm run bundle` in session-core first.")
        built.forEach { it.copyTo(File(assets.get().asFile, it.name), overwrite = true) }
    }
}
tasks.named("preBuild") { dependsOn(sessionCore) }
