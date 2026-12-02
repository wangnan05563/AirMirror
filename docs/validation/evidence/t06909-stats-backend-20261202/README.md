# T06909 `[stats]` 后端/编码耗时字段证据（2026-12-02）

## 目的

验证 `[stats]` 不再用 `encode=0ms` 同时表示「FFmpeg 路径」和「编码耗时为 0」：

- `backend=ffmpeg` 时 `encode=n/a`（FFmpeg 子进程不暴露逐帧编码耗时，明确标为「未测」）；
- `backend=jcodec` 时 `encode=<ms>` 为 JCodec 实测均值；
- `gen=` 为接收端下发的画质上限代次。

## 现场

- 接收端：AVD `mb_verify34`（API 34，x86_64），当前 HEAD 构建的 debug APK，接收页取 6 位码；
- 发送端：`:pc-client:installDist` 产物，`adb -s emulator-5554 forward tcp:41533 tcp:41523`；
- 请求档 `1280x720@15`，`--capture desktop --audio false`。

## 结果

FFmpeg 路径（`-Dairmirror.ffmpeg=D:\code\Data_ffmpeg\bin\ffmpeg.exe`，见 `ffmpeg-path.log`）：

```text
[status] FFmpeg 原生采集：D:\code\Data_ffmpeg\bin\ffmpeg.exe
[status] FFmpeg 采集 1280x720@15 12000kbps（上限代次 1）
[stats] frames=1 fps=0.2 req=15 backend=ffmpeg gen=1 encode=n/a
[stats] frames=27 fps=25.5 req=15 backend=ffmpeg gen=1 encode=n/a
[stats] frames=42 fps=14.7 req=15 backend=ffmpeg gen=1 encode=n/a
```

JCodec 回退（不传 `airmirror.ffmpeg`，见 `jcodec-path.log`）：

```text
[status] 回退 JCodec（低帧率，原因=no-ffmpeg）：1280x720@15
[stats] frames=1 fps=0.8 req=15 backend=jcodec gen=1 encode=740ms
[stats] frames=3 fps=1.2 req=15 backend=jcodec gen=1 encode=658ms
[stats] frames=5 fps=1.6 req=15 backend=jcodec gen=1 encode=567ms
```

## 判读

- 同一字段名不再把「FFmpeg 未暴露耗时」写成 0；`encode=n/a` 只能判「未测」，不能判「编码快」。
- JCodec 负对照中 `backend` 变为 `jcodec` 且 `encode` 有真实非零值，两条路径可机器区分。
- 未完成项：FFmpeg 侧逐帧耗时需在父/子进程间另加时间戳或 CPU 采样，本轮未做；因此 `backend=ffmpeg` 仍不能给出非零 `encode`。
