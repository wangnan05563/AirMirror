plugins {
    kotlin("jvm")
    application
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

dependencies {
    implementation(project(":protocol-core"))
    implementation("org.jcodec:jcodec:0.2.5")
    implementation("org.jcodec:jcodec-javase:0.2.5")
    // 二维码编解码与 PC 摄像头取帧：ZXing core 为 Apache-2.0 纯 Java；webcam-capture 仅用于 PC 扫码预览。
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.github.sarxos:webcam-capture:0.3.12")
    // WASAPI 回环采集：Windows COM 接口通过 JNA 直接调用，不要求系统装“立体声混音”虚拟设备。
    implementation("net.java.dev.jna:jna:5.6.0")
    // T08621：PC 端 UI 升级（仅外观与布局层，不改控件/业务逻辑）。
    // FlatLaf 提供统一主题令牌与 HiDPI 缩放（Apache-2.0）；MigLayout 提供两栏、grow/push 与窄屏重排（BSD-3-Clause）。
    // MigLayout 11.5.x 的 class 版本是 65（要求 Java 21），本项目运行时是 Java 17，固定用 11.4.2（class 55）。
    implementation("com.formdev:flatlaf:3.8")
    implementation("com.miglayout:miglayout-swing:11.4.2")
    testImplementation("junit:junit:4.13.2")
}

application {
    mainClass.set("io.github.wangnan05563.airmirror.pc.Main")
}

tasks.named<Sync>("installDist") {
    // 未传 FFmpeg 目录时不应读取无值 provider：否则 installDist 直接失败，
    // 连 AWT + JCodec 的无 FFmpeg 兜底都打不出来。
    providers.gradleProperty("airmirrorFfmpegDir").orNull?.let { dir ->
        from(file(dir)) { into("ffmpeg") }
    }
}

tasks.withType<Test>().configureEach {
    useJUnit()
    providers.gradleProperty("airmirrorFfmpeg").orNull?.let {
        systemProperty("airmirror.ffmpeg", it)
    }
}

