# Remote ACP 子任务部署指南（VPS 部署 `agy acp`）

本文档说明如何在远程 Linux VPS 上部署官方 **Google Antigravity CLI (`agy acp`)**，并通过轻量 WebSocket 桥接安全接入手机端 SillyGirl App 的 **子 Agent（Remote ACP）**，实现手机主 Agent 将复杂代码编写、仓库分析、深度研究等任务委派给远端 `agy` 执行。

---

## 1. 架构说明

```text
手机端 SillyGirl App (SubAgentRunner / AcpClient)
        │
        │  WSS (HTTPS) 或 Tailscale WS + Bearer Token
        │  标准 ACP JSON-RPC 2.0
        ▼
VPS: agy_acp_bridge.py (scripts/acp-bridge/agy_acp_bridge.py)
        │
        │  newline-delimited JSON-RPC over stdio
        ▼
VPS: 官方未修改的 `agy acp` 子进程（每次任务独立拉起，断开自动回收）
```

- **合规性**：VPS 上运行的是官方未修改的 `agy acp`，App 侧仅通过标准 **Agent Client Protocol (ACP)** 与其通信，不提取或接触 OAuth Token。
- **隔离性**：每个连接拉起独立子进程，任务完成或连接断开后自动清理进程。

---

## 2. 前置条件

- **VPS 系统**：推荐 **Ubuntu 22.04+ / Debian 12+**（x86_64 或 ARM64，满足 `glibc >= 2.28`、`libstdc++`）。
- **Python**：Python 3.9+ 及 `pip3`。
- **账号**：已开通 Google Antigravity（AGY）的 Google 账号。
- **网络连通方式**（二选一）：
  - **Tailscale**（推荐，免域名免证书，端到端加密内网直连）；
  - **公网域名 + Caddy / Nginx**（自动签发 HTTPS/WSS 证书）。

---

## 3. VPS 端部署步骤

### 3.1 上传桥接脚本到 VPS

在本地电脑的仓库根目录执行（替换 `ubuntu@你的VPS_IP`）：

```bash
scp scripts/acp-bridge/agy_acp_bridge.py \
    scripts/acp-bridge/agy-acp-bridge.service \
    ubuntu@你的VPS_IP:~/
```

### 3.2 安装并登录官方 `agy`

SSH 登录 VPS 后执行：

```bash
ssh ubuntu@你的VPS_IP

# 1. 安装 Antigravity CLI
curl -fsSL https://antigravity.google/cli/install.sh | bash
source ~/.bashrc

# 2. 验证安装与 ACP 子命令
agy --version
agy acp --help

# 3. 无头环境登录（终端会输出授权 URL，复制到本地浏览器完成登录）
agy acp --login
```

### 3.3 安装桥接依赖并试运行

```bash
pip3 install --user websockets
mkdir -p ~/workspace

# 生成强随机 Bearer Token（妥善保存，稍后填入手机 App）
export ACP_BRIDGE_TOKEN="$(openssl rand -hex 32)"
echo "ACP_BRIDGE_TOKEN=$ACP_BRIDGE_TOKEN"

# 前台试运行（默认监听本机 127.0.0.1:8765/acp）
python3 ~/agy_acp_bridge.py \
  --host 127.0.0.1 \
  --port 8765 \
  --path /acp \
  --cwd ~/workspace
```

> **健康检查**：可在 VPS 本机执行 `curl http://127.0.0.1:8765/health`，返回 `ok` 表示服务正常。

---

## 4. 安全暴露给手机端（任选一种）

> 请勿将明文 `ws://` 直接裸奔暴露到公网。公网访问请务必使用 `wss://`（TLS），或走 Tailscale 加密内网。

### 方式 A：Tailscale 内网直连（最简单）

1. 在 VPS 和手机上安装并登录同一个 Tailscale 账号。
2. 在 VPS 上查看 Tailscale IP：
   ```bash
   tailscale ip -4
   # 示例输出：100.64.0.12
   ```
3. 启动桥接时将 `--host` 设为该 Tailscale IP：
   ```bash
   python3 ~/agy_acp_bridge.py --host 100.64.0.12 --port 8765 --path /acp --cwd ~/workspace
   ```
4. 手机 App 中填写的地址为：`ws://100.64.0.12:8765/acp`。

### 方式 B：域名 + Caddy 自动 HTTPS/WSS 反代

1. 将域名（如 `acp.example.com`）的 A 记录解析到 VPS 公网 IP，并放行防火墙 `80` / `443` 端口。
2. 安装 Caddy 后编辑 `/etc/caddy/Caddyfile`：
   ```caddy
   acp.example.com {
       reverse_proxy 127.0.0.1:8765
   }
   ```
3. 重载 Caddy：
   ```bash
   sudo systemctl reload caddy
   ```
4. 手机 App 中填写的地址为：`wss://acp.example.com/acp`。

### 方式 C：Nginx 反代（如已有 Nginx）

```nginx
location /acp {
    proxy_pass http://127.0.0.1:8765/acp;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Host $host;
    proxy_read_timeout 600s;
    proxy_send_timeout 600s;
}
```

---

## 5. 配置 systemd 后台常驻与开机自启

编辑 `~/agy-acp-bridge.service`，修改其中的 `User`、`WorkingDirectory`、`ACP_BRIDGE_TOKEN` 以及 `ExecStart` 中的 `--host` / `--cwd`：

```ini
[Service]
User=ubuntu
WorkingDirectory=/home/ubuntu
Environment=PATH=/home/ubuntu/.local/bin:/usr/local/bin:/usr/bin:/bin
Environment=ACP_BRIDGE_TOKEN=替换为你生成的Token
ExecStart=/usr/bin/python3 /home/ubuntu/agy_acp_bridge.py --host 127.0.0.1 --port 8765 --path /acp --cwd /home/ubuntu/workspace
```

启用服务并查看日志：

```bash
sudo cp ~/agy-acp-bridge.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now agy-acp-bridge

# 查看运行状态与实时日志
sudo systemctl status agy-acp-bridge
sudo journalctl -u agy-acp-bridge -f
```

---

## 6. 手机 App 端配置与使用

1. 打开 App：
   - **长按主页顶部 ACP 图标**（位于终端图标右侧），或进入 **设置 → 开发者 → 远程 ACP 服务器** → 点击右上角 **+**。
2. 按下表填写：

   | 字段 | 示例值 | 说明 |
   |---|---|---|
   | 名称 | `AGY (VPS)` | 控制台顶部与主 Agent 委派时显示的名称 |
   | 描述 | `运行在 VPS 上的 Antigravity，擅长写代码、分析仓库与深度研究` | 决定主 Agent 何时自动把任务委派给它 |
   | ACP WebSocket 地址 | `wss://acp.example.com/acp` | 必须以 `ws://` 或 `wss://` 开头 |
   | Bearer Token | `<ACP_BRIDGE_TOKEN>` | 与 VPS 端保持一致 |
   | 远端工作目录 cwd | 留空或 `/home/ubuntu/workspace` | 留空时自动使用 VPS 桥接的 `--cwd` |
   | 自动批准远端工具权限请求 | 勾选（默认） | 关闭后在 ACP 控制台底部弹出手动审批按钮 |
   | 允许主 Agent 自动委派任务 | 勾选（默认） | 开启后主 Agent 可在对话中自动委派任务到此服务器 |
   | 额外指令 | 可选 | 例如 `回答请保持中文并尽量简洁` |

3. 点击弹窗左下角 **「测试连接」**，显示 `Connected: ...` 后点击 **保存**。
4. **两种使用方式**：
   - **独立控制台直连**：短按主页顶部的 **ACP 图标**，进入与主聊天页同风格的气泡聊天控制台，直接与远端 `agy acp` 多轮对话、查看流式输出与工具调用、随时点击停止或新建会话。
   - **主 Agent 自动委派**：在主聊天页直接说「让 AGY (VPS) 帮我分析 ~/workspace 下的项目」，主 Agent 会自动通过 `delegate` 委派给它执行。

---

## 7. 本地 Mac + Android 模拟器快速联调

如果想先在本地电脑和模拟器上验证，无需 VPS：

1. 在本地 Mac 终端启动桥接（本机已安装并登录 `agy`）：
   ```bash
   pip3 install websockets
   export ACP_BRIDGE_TOKEN="dev-test-token"
   python3 scripts/acp-bridge/agy_acp_bridge.py --host 0.0.0.0 --port 8765 --path /acp --cwd "$PWD"
   ```
2. 在 Android 模拟器的 App 中填写：
   - **ACP WebSocket 地址**：`ws://10.0.2.2:8765/acp`（`10.0.2.2` 在模拟器中自动映射到宿主机 `localhost`）
   - **Bearer Token**：`dev-test-token`
3. 点击 **「测试连接」** 即可验证。

---

## 8. 常见问题排查

| 现象 | 可能原因与解决办法 |
|---|---|
| 测试连接报 `HTTP 401` | Bearer Token 不一致，检查 VPS `ACP_BRIDGE_TOKEN` 与 App 输入是否有多余空格。 |
| 测试连接报 `HTTP 404` | WebSocket 路径不匹配，确认地址末尾包含 `/acp`（与 `--path` 一致）。 |
| 测试连接超时 | 检查 VPS 防火墙 / 安全组、Caddy/Nginx 反代是否启用了 WebSocket 升级头，或 Tailscale 是否在线。 |
| 握手成功但执行报错 | 在 VPS 上执行 `sudo journalctl -u agy-acp-bridge -f` 查看 `[agy stderr]` 输出，常见原因是 `agy` 未登录（重新执行 `agy acp --login`）或 `PATH` 中找不到 `agy`。 |
| 长任务中途断连 | 如使用 Nginx 反代，请把 `proxy_read_timeout` 调大到 `600s` 以上（App 端单次任务超时为 10 分钟，并内置 25 秒心跳 Ping）。 |
| 查看 App 侧调用日志 | 打开 App → **设置 → 开发者 → 查看调试日志**，可直接看到 `AcpClient` 的初始化、耗时、工具调用数与错误信息。 |
