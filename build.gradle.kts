plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
}

// All reproducible Gradle output is collected under release/:
//   release/build/<module>  module build directories
//   release/.gradle         project cache (see gradle.properties)
//   release/kotlin          Kotlin plugin persistent dir (see gradle.properties)
// release/ is the single disposable artifact root, so deleting it and rebuilding
// always reproduces the full set. Non-artifact state (patch sequence) lives in
// .build-state/ and is deliberately kept outside release/.
allprojects {
    // Kotlin 2.0's persistent-dir property must be absolute on Windows; a
    // relative value makes the compiler look for a session path it cannot create.
    extensions.extraProperties["kotlin.project.persistent.dir"] =
        rootProject.layout.projectDirectory.dir("release/kotlin").asFile.absolutePath
    val moduleDir = if (path == ":") "root" else path.removePrefix(":").replace(':', '-')
    layout.buildDirectory.set(rootProject.layout.projectDirectory.dir("release/build/$moduleDir").asFile)
}

// T06912：设备标识守卫的构建门禁入口。pre-commit 用 --staged 只扫暂存区；
// 这里扫全仓，`gradlew checkDevicePii` 与 release.ps1、app:preBuild 共用同一脚本。
val pythonExe = if (System.getProperty("os.name").lowercase().contains("win")) "python" else "python3"
tasks.register<Exec>("checkDevicePiiSelfTest") {
    group = "verification"
    description = "设备标识守卫自测（T06912）"
    commandLine(pythonExe, rootProject.file("tools/check-device-pii.py").absolutePath, "--self-test")
}
tasks.register<Exec>("checkDevicePii") {
    group = "verification"
    description = "扫描仓库跟踪文件里的设备标识（T06912）"
    dependsOn("checkDevicePiiSelfTest")
    commandLine(pythonExe, rootProject.file("tools/check-device-pii.py").absolutePath, rootProject.projectDir.absolutePath)
}
