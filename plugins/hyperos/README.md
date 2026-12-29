# HyperOS 深度集成套件

将一个 APK 导入 Theta，在插件设置中打开「HyperOS 深度集成套件」。需要 Root 和 LSPosed。两个功能默认关闭，开关在写入后回读确认。每次手势触发时重新读取对应设置。请在 Theta 和 LSPosed 中仅启用所需作用域，注意保留原槽位配置。

| 功能 | 作用域 | 使用条件 |
| --- | --- | --- |
| 长按电源键唤醒 Theta | 系统框架 system | 在 HyperOS 中将长按电源键设为唤起语音助理。支持快捷分发器的四参数和五参数版本，重复信号在成功后的 750 毫秒内合并。关机、SOS、双击与其他快捷动作保留。 |
| Google 一圈即搜 | 小爱 com.miui.voiceassist | 在系统允许小爱使用 Google 识屏且小爱服务有访问保护时，处理导航条或 Home 长按识屏请求。屏幕信息可能由系统提供给 Google，请按需开启。 |

不会修改默认助理、按键映射、系统服务或系统权限。不监听触摸事件。未找到对应系统接口、配置关闭或无法发起调用时保留原动作。设置页「已加载」表示插件已加载进对应进程，实际唤醒和识屏需在目标 ROM 上验证。停用时先关闭两个开关，再停用插件和对应作用域。

运行 `./gradlew :plugins:hyperos:testDebugUnitTest :plugins:hyperos:lintDebug :plugins:hyperos:assembleDebug`，测试包位于 `plugins/hyperos/build/outputs/apk/debug/hyperos-debug.apk`。测试包使用调试签名，仅供本地验证。
