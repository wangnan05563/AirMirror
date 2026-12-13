T08573 断线释放复测摘要（2026-12-13 12:48，PING/PONG 心跳修复后）

- 代码提交：a2c5a9c76448b5bd34c419d1a0c94370065fd2c5
- 环境：PC 1280×800，手机 Samsung <MODEL>（Android 15）；PC CLI 1280×720@30。
- A2P 请求 id：235751b3e37c4c4ab847ba54（PC 审计 request → grant ok）。

时间线（PC 目标窗口日志）：
- 12:48:53.328 开始 8 秒 adb input swipe（800,400 → 1200,600）
- 12:48:54.109 PC down Left (215,222)
- 12:48:54.759 执行 adb shell svc wifi disable
- 12:48:55.031 最后一个 move (250,241)
- 12:48:55.669 PC up Left (250,241)；12:48:55.678 up Right
- 从 Wi-Fi 关闭命令到释放：0.910 秒（< 1 秒）
- 从最后一个 move 到释放：0.638 秒
- 回归：`:pc-client:test` 全量通过（BUILD SUCCESSFUL，52s）。
- 8 秒手势原定 12:49:01.328 结束；释放发生在结束前约 5.66 秒，证明是断线释放而非自然抬手。

PC 状态：
- [status] 控制链路 1 秒无心跳应答，释放按键
- [status] 连接中断：……；3 秒后重连

判定：
- 第 3 组「断线 1 秒内释放全部按键」本次通过。
- UAC/锁屏拦截、第 4 组双控制器冲突、第 5 组媒体回归仍未完成；T08573 继续保持 todo / verified=false。
