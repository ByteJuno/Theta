# Theta official themes / 官方主题

Three declarative skins, installed separately from the host APK. No code, network
access, runtime dependency, or safety-color override is included.

| Theme | Appearance | Message style | Corner scale |
| --- | --- | --- | --- |
| Warm Paper 暖纸阅读 | Ivory paper, espresso text, terracotta accents; warm charcoal at night | Editorial | 1.0 |
| Emerald Mist 青岚轻盈 | Sage canvas, white cards, forest emerald; deep botanical dark mode | Bubble | 1.15 |
| Midnight Ink 墨韵极简 | White paper and graphite; OLED black at night | Compact | 0.85 |

Each includes independent light/dark palettes. Compact spacing retains the host's
touch targets. The host validates every supported contrast pair at **4.5:1** or
higher, including primary links on user bubbles and error cards. Safety colors
remain host-owned. This is a palette contract, not a claim of a full WCAG audit.

## Build and install / 构建与安装

From the repository root (Windows: use `gradlew.bat`):

```sh
./gradlew packageOfficialThemes --configuration-cache --configuration-cache-problems=fail
./gradlew :app:testDebugUnitTest --tests '*OfficialThemes*' --configuration-cache --configuration-cache-problems=fail
```

Install **`build/distributions/official-themes.zip`** through Theta's plugin ZIP
import. Review and confirm its digest, enable the data plugin, then select a theme
in **Settings → Appearance and theme**. System/light/dark mode is independent of
the palette selection. Disabling or uninstalling the plugin restores brand colors;
re-enabling does not silently select the theme again.

在插件页导入上述 ZIP，核对并确认摘要后启用插件，再到 **设置 → 外观与主题**
选择皮肤。明暗模式独立选择；停用或卸载会回退默认品牌配色，重新启用需重新选主题。

The ZIP contains only the root manifest and `themes/*.json` (no enclosing folder).
Gradle fixes entry order, timestamps, permissions and UTF-8 names; stored entries
avoid compressor-version differences. JSON is checked out with LF line endings.
The existing app unit tests compare two independently written Gradle ZIPs, compare
every payload byte with its source, parse both palettes and install/restore the
actual ZIP using `PluginDataCatalog`. No workflow edits are required.

## Make your own / 制作自己的皮肤

1. Fork this directory and choose your own manifest `id` and `name`. Keep `schema:
   1`, `type: "data"`, `apiLevel: 1`, and `provides: ["themes"]`. Increase
   `versionCode` for updates; use the same plugin ID only for your own update chain.
2. Give each `themes/<id>.json` a matching `id` and a readable `displayName` (the
   sample names include English and Chinese). Set opaque `#RRGGBB` colors for both
   modes, `cornerScale` in `0.5..1.5`, and `editorial`, `bubble`, or `compact` style.
3. Follow [the host theme contract](../../docs/PLUGIN_THEMES.md). Keep each file
   within 16 KiB. Error/safety slots and unknown fields are forbidden. Check all
   surfaces, user bubbles and error containers, not just background/body text.
4. Adapt the packaging source path and sample identity assertions for your fork;
   retain real parser, contrast, ZIP and lifecycle tests. Install the ZIP in a
   test host and inspect light/dark mode, English/Chinese, small screens and large
   text. JVM validation alone does not establish device visual quality.

社区作者可从这三套配色起步；请改用自己的插件标识，并保留真实解析、对比度及
安装恢复测试。更多自定义字段不会被宿主接受，请以链接中的主题协议为准。
