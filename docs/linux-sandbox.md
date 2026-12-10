# On-device Linux sandbox

Silly Girl ships a real Alpine Linux environment that runs on the device under
[PRoot](https://github.com/OpenMinis/proot). It is the "virtual machine" feature
ported from OpenMinis.

## What it provides

- An interactive terminal (`Settings → Rootfs 管理 → 打开终端`, the home
  screen icon left of "+", or `ai.sillygirl.terminal.TerminalActivity`). Before
  the first install, that entry opens the management screen so the user can
  pick the image.
- A shell action for the agent: `action_type=shell` with a `command` field.
  The command's stdout/stderr and exit code are fed back on the next step.
- Package management with `apk` (verified: `apk update` and `apk add` work),
  plus Python/pip and any other Alpine packages.
- Shared directories between the agent and the terminal:

  | Guest path | Host path |
  |---|---|
  | `/var/sillygirl/workspace` | `files/sillygirl-sessions/default/workspace` |
  | `/var/sillygirl/attachments` | `files/sillygirl-sessions/default/attachments` |
  | `/var/sillygirl/offloads` | `files/sillygirl-sessions/default/offloads` |
  | `/var/sillygirl/browser` | `files/sillygirl-sessions/default/browser` |
  | `/var/sillygirl/shared` | `files/sillygirl-global/shared` |
  | `/var/sillygirl/memory` | `files/sillygirl-global/memory` |
  | `/var/sillygirl/skills` | `files/sillygirl-global/skills` |

- Root filesystem management (`Settings → Rootfs 管理`): status, size and
  path, a read-only file browser for the guest filesystem, package-mirror
  selection with a latency test, create with a minimal or full image,
  reinstall, reset while keeping `/root`, and open the terminal.

## Package mirrors

The rootfs ships pointing at the official Alpine CDN, PyPI and npm. The
`Rootfs 管理 → 镜像` card manages all three:

- **Detect Fast Mirrors** probes every candidate with a `HEAD` request and
  sorts each category by latency. The fastest entry is preselected (but not
  enabled) when the category has no saved choice.
- **Alpine APK**, **Python pip** and **Node.js npm** each open a picker with a
  *Use Mirror* switch. Enabling writes the guest's config file:

  | Category | Guest file |
  |---|---|
  | Alpine APK | `/etc/apk/repositories` (the installed `vX.Y` branch is detected from `/etc/alpine-release`) |
  | Python pip | `/etc/pip/pip.conf` (`index-url` + `trusted-host`) |
  | Node.js npm | `/root/.npmrc` (`registry=`) |

  The shipped file is backed up once as `<file>.bak`; switching the mirror off
  restores it. Selections persist in `SharedPreferences` (`mirror_settings`)
  and `PRootKernel.boot` re-applies them after the default-mount overlay,
  which would otherwise restore the shipped config on every boot.

The mirror endpoints are the same catalog used by OpenMinis
(Official, Tsinghua TUNA, Alibaba, USTC, Huawei, Tencent, LEASEWEB, RWTH,
JAIST, Kakao; PyPI and npm include their respective official registries).

## Browsing the rootfs

`Rootfs 管理 → 浏览 → 浏览文件` opens a read-only browser rooted at
`files/alpine-rootfs`. Taps descend into directories and files open a text
preview (binary files show name, size and host path instead). Absolute
symlinks inside the guest (`/bin -> /usr/bin`) are resolved back under the
rootfs, and navigation is refused if a link would escape it, so the browser
can never wander into Android's own filesystem.

## Agent activity in the terminal

The agent's `shell` action does not run inside the interactive terminal's PTY:
`Sandbox.runShell` executes through the pipe-backed
`ExecutionCoordinator`/`PersistentShell` instead, so its stdout never reaches
`TerminalSession`. To make the work visible, every agent shell call publishes
`Started`/`Output`/`Finished` events to `AgentShellConsole`
(`sandbox/AgentShellConsole.kt`); `TerminalActivity` renders them inline with
an `[agent #N]` prefix and a dim output bar.

- Output is sanitized before display: ANSI/OSC escapes and control bytes are
  stripped so a command cannot clear the screen, move the cursor, or overwrite
  the user's prompt.
- The terminal keeps a bounded history (400 events) and replays it when it
  opens, so opening the terminal mid-command still shows the recent activity.
- The mirror is display-only. Input, prompts, Ctrl-C and resize continue to go
  through the PTY; the agent's own shell is never shared with the user.

## Variants

The first time the VM is created (home-screen terminal icon, or
`Settings → Rootfs 管理`) a dialog asks which image to install:

| Variant | Contents | Compressed | Installed |
|---|---|---|---|
| Minimal (`sandbox_variant_minimal`) | Stock Alpine 3.21: BusyBox + `apk` | 3.8 MB | ~8 MB |
| Full (`sandbox_variant_full`) | Minimal + the development toolchain below | 133 MB | ~415 MB |

The choice is recorded in `alpine-rootfs/.variant`. Reinstalling through
"创建 / 重新安装虚拟机" lets the user switch variants; the reset buttons keep
the current variant. When the agent's `shell` action boots the sandbox before
the user chooses, the full image is the default.

## Preinstalled tools (full variant)

The full rootfs is an Alpine 3.21 userland with these development tools
already installed (no network needed on first boot):

| Category | Packages / commands |
|---|---|
| Languages | `python3` + `pip` (`py3-pip`), `nodejs` + `npm` |
| Build | `build-base` (`gcc`, `g++`, `make`, `binutils`, `musl-dev`, `patch`), `pkgconf`, `linux-headers`, `file` |
| VCS / network | `git`, `curl`, `openssl`, `openssh-client` (ssh/scp/sftp) |
| Editors | `vim`, `nano`, BusyBox `vi` |
| Data / search | `jq`, `sqlite`, `ripgrep`, `fd` |
| Process / multiplexing | `tmux`, `htop`, BusyBox `ps`/`top` |
| System | `bash`, `ca-certificates`, full BusyBox applet set, `apk` |

Additional packages can be installed with `apk add --no-cache <package>`.
Not bundled: CMake, Autoconf/Automake/Libtool, Python development headers
(`python3-dev`), and heavy runtimes (Java, Go, Rust, PHP, Ruby, Perl, Docker,
ffmpeg). Install them on demand, e.g. `apk add --no-cache cmake`.

## Architecture

| Component | File | Purpose |
|---|---|---|
| `RootfsManager` | `sandbox/RootfsManager.kt` | Extracts the bundled Alpine rootfs from assets, applies the default-mount overlay, writes DNS, reset/keep-user-data |
| `MirrorManager` + `MirrorCatalog` | `sandbox/MirrorManager.kt` | apk/pip/npm mirror catalog, latency probes and config-file application |
| `SandboxSettingsActivity` | `sandbox/` | Rootfs management UI (status, browse, mirrors, reset) |
| `MirrorCategoryActivity` | `sandbox/` | Per-category mirror picker with speed test |
| `RootfsFileBrowserActivity` | `sandbox/` | Read-only guest filesystem browser and text preview |
| `PRootKernel` | `sandbox/PRootKernel.kt` | Boots the sandbox, builds proot command lines, owns the global environment and bind mounts |
| `ExecutionCoordinator` + `PersistentShell` / `FreshProcessShell` | `sandbox/` | Warm/cold shell execution, per-session serialization, timeouts, stop, seccomp self-heal |
| `TerminalSession` + `PtyBridge` | `sandbox/` + `src/main/jni/pty_bridge.c` | A real PTY (`forkpty`) so interactive programs, Ctrl-C, arrow keys and resize work |
| `AgentShellConsole` | `sandbox/AgentShellConsole.kt` | Read-only event bus that mirrors the agent's shell commands/output into the terminal |
| `TerminalEmulator` + `TerminalView` | `terminal/` | ANSI/xterm state machine and a native Canvas renderer |
| `Sandbox` | `sandbox/Sandbox.kt` | Process-wide entry point used by the agent and settings |
| `SandboxSettingsActivity` | `sandbox/` | Rootfs management UI |
| `TerminalActivity` | `terminal/` | Interactive terminal UI with an accessory key bar |

## Assets

- `assets/alpine-minirootfs-minimal.tgz` — stock Alpine 3.21 aarch64
  minirootfs, gzip-compressed (~3.8 MB).
- `assets/alpine-minirootfs-full.tgz` — the same rootfs with the development
  packages listed above, gzip-compressed (~133 MB).
- `assets/default_mount/` — files overlaid onto the rootfs on every boot
  (`/etc/profile.d/sillygirl.sh`, `/root/.ashrc`, pip config, hostname).
- `jniLibs/arm64-v8a/libproot.so` and the two loader ELFs. They are shipped as
  `jniLibs` because Android only allows executing files from the app's native
  library directory; `android:extractNativeLibs="true"` is required.

The sandbox is aarch64-only because the bundled PRoot is built for arm64.
Other ABIs show "Engine unavailable for this ABI" in settings.

## Agent tool

`phone_action` gained a `shell` action type and two parameters:

```json
{
  "action_type": "shell",
  "command": "apk add --no-cache curl",
  "timeout_seconds": 600
}
```

`AgentEngine` runs it through `Sandbox.runShell`, emits a `shell` step result,
and injects the formatted output into the next user message. Stopping the agent
kills the running command.

## Licensing

PRoot is GPL-2.0, Alpine packages carry their own licenses, and the sandbox and
terminal code are ported from GPL-3.0 OpenMinis. See `NOTICE` for details.
