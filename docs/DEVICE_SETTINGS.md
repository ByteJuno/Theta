# 设备设置

在设备权限页进入「显示与热点」，按需授权修改系统设置。可随时从系统页面撤销。返回 Theta 时刷新权限状态。

- `next_alarm` 只返回系统报告的下一个闹钟及本地时间。完整的 ColorOS 闹钟列表和编辑由 ColorOS 插件提供。
- `device_settings` 每次都要求用户确认，禁止后台运行和长期授权。调节亮度会关闭自动模式，允许 1% 到 100%，完成后回读。可单独恢复自动亮度。
- 在前台会话可用只读工具 `device_settings_status` 查询系统记录的亮度百分比、自动亮度模式、自动息屏设置及 Android 16 以上的 Wi-Fi 互联网热点状态。查询无需授予修改系统设置权限。热点状态不包括仅本地热点、连接设备和密码。系统未返回状态时显示不可用。
- 查询自动息屏时长时指定 `setting=screen_timeout`，返回系统当前设置的毫秒值 `configured_ms`。修改时指定 `action=screen_timeout` 和整数 `seconds`，范围为 15 到 1800 秒。确认后更改会一直保留。目标已满足时不写入，否则回读核对，并返回原值 `previous_ms`。不确定时请到显示设置检查。此值是[系统配置的闲置时限](https://developer.android.com/reference/android/provider/Settings.System#SCREEN_OFF_TIMEOUT)，设备策略可能缩短实际等待时间。
- Android 16 及以上通过系统接口请求开关 Wi-Fi 互联网热点。状态已符合目标时不会重复请求。请求成功后仍要等 Android 报告目标状态，才会确认结果。设备策略或运营商可能拒绝。若未确认结果，先到设置核实状态，Theta 不会自动重试。
- 支持打开显示、网络、蓝牙、互联网、闹钟和计时器页面。打开面板不会自动切换设置。
