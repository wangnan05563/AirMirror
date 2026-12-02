# T06826 缓冲水位口径——证据

## 结论

40–80ms 不是目标水位，是两条刹车线：

- `UNDERRUN_GUARD_MS=40`：总缓冲低于它不再追帧，防抽穿声卡。
- `LATENCY_GUARD_MS=80`：总缓冲高于它不再垫静音，防加延迟。
- 视频扣帧走 `VideoHold` 帧口径（p50 6 帧/p90 8 帧），30fps 折 200/267ms、60fps 折 100/133ms。

## 实测数据来源

T06121 三轮接收端 `缓冲` 日志 p50=107 / 158 / 166ms；原始 `.scratch` 文件已丢失，本报告按 T06121 `handle_result` 正文转录，不伪造新采样。

## 验证

- `./gradlew :app:testDebugUnitTest --tests ...AvSyncTest`：17 tests / 0 failures / 0 errors。
- `python tools/check-device-pii.py .`：0 命中。
- `python scripts/verify-evidence.py`：19 桶 / 145 文件 / 0 失败。

## 文件

- `avsync-tests.txt`：定向测试命令与 XML 计数。
- `source-audit.txt`：旧常量名清零、新常量落点与引用。
- `guards.txt`：两条发布守卫结果。
- `buffer-data.txt`：三轮数据与分析口径。
