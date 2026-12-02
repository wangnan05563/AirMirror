# T06919 信令会话鉴权冒烟证据（2026-12-02）

## 复现

```powershell
cd D:\code\otherProjects\AirMirror
python scripts\test-signal-auth.py
```

脚本自行拉起 `scripts/signal-server.py` 的临时实例（127.0.0.1 随机端口），按线协议完成：

1. 接收端 `MATCH` 登记码哈希，回执下发 `X-AirMirror-Session-Token`。
2. 发送端 `MATCH` 命中同一码哈希，拿到独立 token。
3. 发送端持 token 上报候选 → 200。
4. 发送端持 token 查询对端候选 → 200，候选字节完整。
5. 无 token 查询 → 403；伪造 token 查询 → 403；伪造 token 上报 → 403。
6. 持 token `ABORT` → 200。

## 结果

`PASS signaling auth smoke`（退出码 0）。本次运行服务端日志见 `server.log`，可见：

- 没有任何 32 位十六进制 sessionId；
- 没有任何候选地址（样例 `198.51.100.7:4567`）；
- 访问日志只保留 `[方法] 路由`，query 与 request-line 均未落盘；
- 4 次未授权请求均记录 `[AUTH] candidates rejected without session capability token` 计数告警。

## 对应实现

- `scripts/signal-server.py`：`Store.issue_token/check_token/check_session_token`；`MATCH` 200 回执下发 token；候选上报/查询/放弃校验 token；`log_message` 仅记路由。
- `app/src/main/java/.../crossnet/Signaling.kt`：`SignalingTransport.Response.sessionToken`、带 header 的 `post/get` 重载、`SignalingClient` 按 sessionId 缓存 token 并随请求发送。
- 单测：`app/src/test/java/.../crossnet/SignalingTest.kt` 新增「配对回执的会话 token 会带在候选上报与查询上」。
