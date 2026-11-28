package io.github.wangnan05563.airmirror

import android.app.Application
import android.content.res.Configuration
import io.github.wangnan05563.airmirror.ui.ThemeRuntime

/**
 * T06664：在进程启动与系统明暗切换时安装当前主题。
 *
 * Activity 只负责按 [ThemeRuntime] 的当前值构建视图，不再各自判断 night mode。
 */
class AirMirrorApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ThemeRuntime.applySystem(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        ThemeRuntime.applySystem(this)
    }
}
