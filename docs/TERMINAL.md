# 交互终端

在聊天的对话详情右上角点终端图标，即可在项目目录中打开本机 Shell。再次进入会回到这个目录对应的快捷会话。从设置页打开终端，可以选择目录、Linux 环境或启动命令。命令留空时启动交互式 Shell。

- 点 **＋** 新建标签。切换标签或回到聊天时，Shell 继续运行。点 **停止** 结束当前会话。应用进程退出后无法重新连接到原会话。
- 可使用实体键盘或屏幕键盘。左右滑动辅助键栏可找到 Esc、Tab、方向键、翻页和字号按钮。点 Ctrl 或 Alt 再按字母可发送组合键。Ctrl+C 会中断前台程序。
- 上下滑动可浏览输出。长按并拖动选择文字，再点 **复制**。未选中文字时复制当前缓冲区的末段。粘贴多行文本可能立即执行命令。
- 每个会话保留独立的终端状态，普通屏幕可回看 3,000 行。渲染器重建时最多能重放最近 512 KiB 的字节。离开页面后若渲染器暂停且积压超过这个范围，早期输出和部分屏幕状态可能丢失。

## 实现和依赖

手动会话使用 Android NDK 创建的 PTY。窗口尺寸变化会传给前台程序。终端界面只加载 APK 内的静态资源，禁用网络访问和 OSC 52 剪贴板操作。工具与插件的终端接口仍使用独立的管道会话，无法通过这些接口列出、读写或停止手动会话。

模拟器资源保存在 `app/src/main/assets/terminal/`。升级时从 npm 获取下列 MIT 包，逐项复制原文件并同步许可证。构建和运行均不需要 Node.js。

| npm 包 | 包内文件 | APK 资源目录下的目标 |
| --- | --- | --- |
| `@xterm/xterm@6.0.0` | `lib/xterm.js` 和 `css/xterm.css` | `terminal/vendor/` |
| `@xterm/addon-fit@0.11.0` | `lib/addon-fit.js` | `terminal/vendor/` |
| 以上两个包 | 各自的 `LICENSE` | `licenses/xterm.txt` 和 `licenses/xterm-addon-fit.txt` |

```sh
npm pack --ignore-scripts @xterm/xterm@6.0.0 @xterm/addon-fit@0.11.0
```

## Android 验证

构建并在测试设备安装 `:app:assembleDebug` 和 `:app:assembleDebugAndroidTest` 的产物。通过设备测试工具执行以下系统命令，确认返回 `PASS PTY`。

```sh
am instrument -w io.github.bytejuno.thetacore.test/io.github.bytejuno.thetacore.terminal.PtyInstrumentation
```

测试覆盖控制终端、窗口尺寸、UTF-8 原始输入、前台信号、会话隔离、备用屏幕、返回页面、大段输出和作业回收。受监督会话用应用自身的 UID 运行。实际的 Root 授权、chroot 和 proot 需要在配置好相应运行环境的设备上另行验证。
