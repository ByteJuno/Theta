# Linux 环境与工具

在设置的宿主能力页操作。Alpine、Ubuntu、Debian 可以同时安装，内置镜像针对 ARM64。其余自定义镜像共用一个单独的环境。

- 安装完成后，终端默认使用新环境。可在安装页或工具页切换，重启后保留选择。运行 Linux 命令或会话时，先结束它们再切换、替换或删除环境。
- 重新安装前会显示将要覆盖的环境。确认后会删除该环境内的文件，请先备份。移除当前环境后需要手动选择其他环境，终端不会自行切换。
- 升级时沿用原环境的路径、文件和挂载记录。旧版通过非内置地址安装的镜像按自定义环境保留。新版使用镜像站时，填写与内置镜像一致的 SHA-256 并通过校验后，才会归入对应发行版。

- 安装页在解压前校验内置 URL 的 SHA-256，切换到自定义地址也不能覆盖官方校验值。自定义归档可提供独立校验值，留空时会提示风险。
- Alpine 3.21.3 [发布校验文件](https://dl-cdn.alpinelinux.org/alpine/v3.21/releases/aarch64/alpine-minirootfs-3.21.3-aarch64.tar.gz.sha256) 和 Ubuntu Base 24.04.5 [发布校验清单](https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/SHA256SUMS) 与预设一一对应。Ubuntu 保留历史配置 ID `debian-toolchain`。
- Debian 13 Trixie 使用 [Termux proot-distro v4.29.0](https://github.com/termux/proot-distro/releases/tag/v4.29.0) 的 ARM64 归档 `debian-trixie-aarch64-pd-v4.29.0.tar.xz`。SHA-256 为 `3834a11cbc6496935760bdc20cca7e2c25724d0cd8f5e4926da8fd5ca1857918`，预设 ID 是 `debian-trixie`。只对通过该校验的镜像去掉固定外层目录，确认存在 `usr/bin/apt-get` 后才替换旧环境。镜像地址可自定义，使用镜像站时请同时填写此校验值。普通 TAR、Gzip 和 XZ 归档按原始目录结构解压。
- 工具页按当前环境里的文件检查 Python、uv、Node.js、npm、SSH 客户端和 SSH 服务端。安装命令经用户确认后在 Linux 终端运行，使用环境自带的包源，uv 通过独立虚拟环境中的 pip 安装。SSH 服务端单独安装并准备主机密钥。安装入口不会主动启动服务，也不会配置监听地址、登录账户或防火墙。Debian 和 Ubuntu 安装期间使用临时服务策略阻止包脚本启动服务，安装退出时清理。已有策略时保留原文件并停止，用户可在终端手动安装。软件包和安装脚本随上游包源变化，使用 Root 模式前请核实来源。安装结束通过 `command -v` 复查。
- 文件页可以单独选择要浏览的发行版，不改变终端默认环境和工作区设置。只读浏览隐藏符号链接和特殊文件。每页最多 24 项，每个目录最多检查 16,384 项，预览上限为 32 KiB UTF-8 文本。运行中、存在挂载或处于恢复模式时不可读取。结束会话后可显式解除遗留挂载，浏览文件本身不会申请 Root。
