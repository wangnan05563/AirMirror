# 悬浮提示取证（Swing Tooltip）

Swing 的 Tooltip 是独立 Window，离屏渲染（headless）画不出来。要拿「鼠标悬浮在图标按钮上」的真实截图，
用本程序起一个真窗口、把光标移上去、截屏，最后把光标挪回原位。

窗口里的按钮来自生产代码 `PcUi.iconAction` 与同一套 `PcIcon` 矢量图标，不是另画的 mock。

## 依赖

先构建 PC 发行包（生成 `release/build/pc-client/install/pc-client/lib/`）：

```
gradlew.bat :pc-client:installDist -x checkDevicePii
```

## 运行（需要真实桌面会话，不能在 headless / RDP 断开的会话里跑）

```
javac -encoding UTF-8 -cp "release\build\pc-client\install\pc-client\lib\*" -d build\tooltip-shot tools\ui-hover-tooltip-shot\TooltipShot.java
java -cp "release\build\pc-client\install\pc-client\lib\*;build\tooltip-shot" TooltipShot docs\assets\t08730-icon-buttons-20261210\t08730-hover-tooltip.png
```

输出图里应能看到「文件」按钮被悬停（蓝色描边）以及下方提示「文件：打开双栏文件传输」。

## 说明

- Windows 中文环境的 `javac` 默认按 GBK 读源码，必须带 `-encoding UTF-8`，否则中文字面量编译失败。
- 程序结束前会 `System.exit(0)`，因为 Swing 的 EDT 是非守护线程，`dispose()` 之后 JVM 不会自己退出。
