# 在 VPS 上部署 `agy acp` 并接入手机 App 子任务

本目录提供一个轻量的 WebSocket ↔ `stdio` 桥接脚本，让你可以在 Ubuntu / Debian VPS 上运行**未修改的官方 `agy acp`**，并通过手机 App 的 **设置 → 子 Agent（Remote ACP）** 将复杂编码、研究任务委派给它。

## 1. 在 VPS 上安装并登录 `agy`

建议使用 **Ubuntu 22.04+ / Debian 12+**（x86_64 或 ARM64，满足 `glibc >= 2.28`）：

```bash
curl -fsSL https://antigravity.google/cli/install.sh | bash
source ~/.bashrc

# 确认安装与 ACP 支持
agy --version
agy acp --help

# 在无头 VPS 上登录你的 Google Antigravity 账号（按提示在浏览器打开链接完成授权）
agy acp --login
```

## 2. 安装桥接依赖并测试运行

```bash
pip3 install --user websockets
mkdir -p ~/workspace

# 生成一个随机鉴权 Token（后面填到 App 里）
export ACP_BRIDGE_TOKEN="$(openssl rand -hex 32)"
echo "Your token: $ACP_BRIDGE_TOKEN"

# 启动桥接（默认监听 127.0.0.1:8765/acp）
python3 agy_acp_bridge.py --host 127.0.0.1 --port 8765 --path /acp --cwd ~/workspace
```

## 3. 安全暴露给手机 App（任选一种）

### 方式 A：Tailscale 内网直连（最简单，免域名免证书）
1. 在 VPS 和手机上安装并登录同一个 Tailscale 账号。
2. 桥接启动时绑定 VPS 的 Tailscale IP（例如 `100.x.y.z`）：
   ```bash
   python3 agy_acp_bridge.py --host 100.x.y.z --port 8765 --path /acp --cwd ~/workspace
   ```
3. App 里填写：`ws://100.x.y.z:8765/acp`。

### 方式 B：域名 + Caddy 自动 HTTPS/WSS 反代（公网安全访问）
在 Caddyfile 中添加：
```caddy
acp.yourdomain.com {
    reverse_proxy 127.0.0.1:8765
}
```
App 里填写：`wss://acp.yourdomain.com/acp`。

## 4. 配置 systemd 开机自启（可选）

编辑 `agy-acp-bridge.service` 中的 `User`、`ExecStart` 路径和 `ACP_BRIDGE_TOKEN`，然后执行：

```bash
sudo cp agy-acp-bridge.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now agy-acp-bridge
sudo journalctl -u agy-acp-bridge -f
```

## 5. 在手机 App 中添加为子 Agent

1. 打开 App → **设置 → 子 Agent（Sub Agents）** → 点击 **+**。
2. 填写：
   - **名称**：例如 `AGY (VPS)`
   - **描述**：例如 `运行在 VPS 上的 Google Antigravity Agent，擅长复杂代码编写、仓库分析与深度技术研究`
   - **后端类型**：选择 **远程 ACP（如 VPS 上的 AGY）**
   - **ACP WebSocket 地址**：填入 `wss://acp.yourdomain.com/acp`（或 Tailscale `ws://100.x.y.z:8765/acp`）
   - **Bearer Token**：填入上面生成的 `ACP_BRIDGE_TOKEN`
   - **远端工作目录 cwd**：可选，留空自动使用 VPS 的 `--cwd`
3. 点击 **「测试连接」**，看到 `Connected: ...` 即可保存。
4. 之后在对话中直接让主 Agent 委派任务（例如「让 AGY (VPS) 帮我分析 xxx 项目」），主 Agent 会自动通过 `delegate` 调用远端 `agy acp`。
