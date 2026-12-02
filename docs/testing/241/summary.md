# #241 联网搜索验证

实现提交 `8369e08bfd38d8c7a306626681e129af45d577e4`，测试树 `4f8cb9fd8718fefda5d4c2722a55745974104b40`，基于 `f4bd38f8e225d4bd3e381d5021cb7e7b7cc18589`。宿主 APK 未生成。

- 完整 `python scripts/preflight.py` 通过，耗时 357.3 秒，启用 `--configuration-cache --configuration-cache-problems=fail`。App 单测 1,244 项，1,235 项通过，9 项跳过，0 项失败。`:agent-core:test` 及 storage-fixture 编译为 UP-TO-DATE。1,038 个英中资源键校验通过。`:app:lintDebug` 无错误，报告 142 项警告。
- 最终树的 WebToolsTest 14 项、WebSettingsStoreTest 6 项、WebDnsTest 3 项、SettingsIntegrationScreenTest 12 项全部通过。覆盖 2,000 字符中文表单、单次跳转解码、广告与不安全链接过滤、去重与截断、正常无结果、202/429 及验证页拒绝、损坏配置禁止请求、保留旧加密记录和用户确认恢复。原有自定义服务、DNS、下载限额、取消和 BlobStore 回归通过。
- 本提交的 Robolectric API 33 原生图形渲染，360 × 640 dp。英文浅色首次进入时无需地址或密钥，默认项和按钮可读。中文深色、1.4 倍字体从 Brave 切回内置后，页面显示保存成功，旧记录已清除。两张 PNG 的 SHA-256 分别为 `426591d1d7416b0769fe26e0102354c1e43a8102940fbe0d8a6a954ab983b1b1` 和 `94d66b1645899ba3a77973a3d3000f682eb57bcc7b97e893e8e889cd61bd3ba8`。
- 本轮网络验证使用本地 TLS MockWebServer。DuckDuckGo 公网可用性及其页面后续变化未验证。宿主 APK 未生成，未操作手机或模拟器。远端 CI、正式模拟器回归与合并由独立审核端执行。

第 1 轮审核在 GPU 上用探针复现了两处错误提示。修复后，网页返回 HTTP 429 时提示稍后重试，搜索服务限流时另有切换服务的建议。DuckDuckGo 返回 204 或 206 时报告不支持的响应，202 和验证页提示稍后重试或切换服务。两项定向回归均通过。
