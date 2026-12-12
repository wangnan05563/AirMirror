# T08573 A2P 授权矩阵真机证据（2026-12-13）

## 环境

- 手机：Samsung SM-G9980（R5CR716VVEM），Android 15，横屏 3200×1440。
- App：`io.github.wangnan05563.airmirror` `0.1.0-m0`，`versionCode=261211009`，安装时间 2026-12-13 02:35:18。
- PC：Windows，仓库 `D:\code\AirMirror`，基线提交 `7d98b34`；本轮只加临时授权夹具，未改产品代码。
- 连接：USB + `adb forward tcp:41523 tcp:41523`，生产 `SenderEngine` 走本机回环连接手机。
- 手机接收页设置 `FLAG_SECURE`，`screencap` 为全黑，因此本目录用 `uiautomator dump` XML 和手机审计 TSV 留证，不用截图。

## 结果矩阵（第 1 组：请求授权）

| 用例 | 结果 | 证据 |
| --- | --- | --- |
| 允许 | 通过（复用 T08614） | `docs/assets/t08614-virtual-mouse-click-20261213/`：真机授权后左键/右键均注入成功。 |
| 拒绝 | 通过 | PC `pc-deny.log`：`REQ id=06e70e16...` → `DECIDE DENY`；手机审计同 id `request` → `deny reason=denied`，间隔 33 ms；界面回到“未控制”。 |
| 30 秒超时 | 通过 | PC `pc-timeout-cancel.log`：`REQ id=e8b8cfa0...` → `WAIT 30s then TIMEOUT` → `DECIDE TIMEOUT`；手机审计同 id `request` → `deny reason=timeout`，间隔 30,041 ms；等待中界面为“等待电脑授权（30 秒内未确认将自动拒绝）”。 |
| 取消 | 通过 | 同日志：`REQ id=851124e2...` 后手机点“停止控制电脑”，审计 `request` → `stop reason=user`，间隔 9,894 ms；PC 打印 `STOPPED id=user`；界面回到“未控制”。 |
| 拒绝后冷却 | **未通过（生产未实现）** | 全仓检索 `ControlAuthorizationGuard(` 只命中 `protocol-core/src/test/.../ControlAuthorizationGuardTest.kt`，`app` 与 `pc-client` 均无引用；`ControlAuthorization.kt` 内的 60 秒 `deniedUntilMs`/`RATE_LIMITED` 只存在于未被生产调用的 guard。手机侧也没有 `consecutiveDenials`/`deniedUntil` 状态。 |

## 关键流水

- 拒绝：`06e70e16b3334cff99c21891`，`request@1797104803132` → `deny@1797104803165`，reason `denied`。
- 超时：`e8b8cfa02170487394a04a6c`，`request@1797105068286` → `deny@1797105098327`，reason `timeout`，30,041 ms。
- 取消：`851124e26a434d47826333da`，`request@1797105138830` → `stop@1797105148724`，reason `user`，9,894 ms。

## 未覆盖

- 第 2 组坐标手势只复用了 T08614 的中心点击与 500 ms 长按右键；四角/边缘 ≤2 px、拖拽、双指滚动未跑。
- 第 3 组安全边界（UAC、锁屏、结束会话、断线 1 秒释放）未跑。
- 第 4 组会话约束（单控制器、第二请求 busy、反向冲突）未跑。
- 第 5 组媒体不回归未跑；当前手机 2.4 GHz 链路曾被压到 720p30，达不到 1080p60 基线。

## 结论

第 1 组除“拒绝后冷却”外已有真机证据；冷却属于产品缺口，不能标 verified。T08573 的五组矩阵仍未收口，保持 `todo`、`verified=false`。
