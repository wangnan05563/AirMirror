# T06922 PIN 无障碍树明文取证明细（2026-12-03）

## 结论

接收端等待页/设置页已不再把 PIN 原文挂进无障碍树。`uiautomator dump` 中 PIN 数字文本节点数为 0，PIN 只由自定义 `PinDigitsView` 画布绘制；读屏用户通过独立「朗读 PIN」入口按需播报。真机与 Robolectric 双侧取证通过。

## 改动

1. 新增 `PinDigitsView`：`View.onDraw` 画四位数字，不设置 `text`，从根上不进入 `uiautomator dump`。
2. `ReceiverActivity.pinDisplay` 改为 `PinDigitsView`，`pinArea` 新增「朗读 PIN」入口：未锁定时按需 `announce` 四位数字，锁定时只播锁定状态。
3. 正常态提示改为「在发送端输入这 4 位数字 · 按朗读 PIN 可播报」，首次渲染不自动播报 PIN。
4. 设置行掩码为「电视 PIN：•••• · 双击修改」，无障碍描述不含 PIN。
5. 新增 `PinA11yGuardTest` 锁死「保留 decorative、保留朗读入口、禁止带 PIN 的无障碍文案」。
6. 顺带修复 `ReceiverActivity` 里 T06918 遗留的 `Theme.dp(..., 4)` 字面量，恢复 `ThemeTokenGuardTest`。

## 验证

- `targeted-tests.txt`：`A11yCopyTest` 25 + `AccessibilityManifestTest` 12 + `PinA11yGuardTest` 1 + `PinAccessUiTest` 7 + `ThemeTokenGuardTest` 9，合计 54 tests，0 failures，0 errors。
- `build.txt`：`:app:assembleDebug :checkDevicePii` 成功，PII 守卫 0 命中、allow=0；APK SHA256 `8edb99f682a17cb3466f2afab945945cc17ce6149af19be4253b215dd2ffc248`。
- `install.txt`：真机 `Success`。
- `pin-page-dump.xml` / `pin-page-summary.txt`：等待页 dump，PIN 数字文本节点 0；画布节点 `android.view.View` 无 text/content-desc；「朗读 PIN」入口存在且描述不含 PIN。
- `settings-page-dump.xml`：设置行 `电视 PIN：•••• · 双击修改`，描述「电视 PIN 设置，双击修改；PIN 不进入无障碍树」。
- `pin-normal-20261203.png`：1920×1080 电视比例正常态，四位数字画布与「朗读 PIN」同屏可见。
- `pin-locked-canvas.png`：锁定态画布数字与倒计时同屏，证明画布渲染路径。
- `PinAccessUiTest.pinReadEntryAnnouncesPinOnlyWhenClicked`：Robolectric `ShadowAccessibilityManager` 捕获 `TYPE_ANNOUNCEMENT`，文本含当前 PIN，证明点击入口才播报。

## 边界

- 本单按候选 2（隐藏 PIN + 显式朗读入口）落地；任务原文写“需产品裁决”，如 Owner 要求改为设置开关或保持现状，需要重开调整。
- 无 TalkBack 人工听感录音；真机 dump 只能证明树里无明文，不能证明读屏音质。
- 全量 JVM 套件 1137 tests 中 `TrustSettingsUiTest.trustListRenamesRevokesAndClearsWithPersistedSnapshots` 仍失败，原因是用例仍按明文快照断言，和 T06923/T06954 的 AndroidKeyStore 密文落盘不一致；该失败在 T06922 改动前即存在，不属本单回归。

## 环境

- 构建/测试：`ACCT-sha256-79e8b1ee\AppData\Local\Temp\airmirror-t06971`
- 真机：Android API35，无线调试；设备名/IP/序列号未写入本目录。
