# 智能药箱子女端

手机端用于远程查看家人的药箱状态、服药记录和家庭关注提醒，以及维护日常用药计划。应用 ID 为 `com.pillbox.family`，可与平板端同时安装。

## 打开与演示

用 Android Studio 打开 `E:/PillboxTablet/PillboxFamily`（从 GitHub 克隆后打开仓库下的 `PillboxFamily`），使用 Gradle JDK 17 或 21、Android SDK 35。最低系统版本为 Android 8.0。运行后在首页点「打开演示」，可在不接服务的情况下体验全部页面，编辑示例计划并查看等待回执的状态。演示数据仅保存在当前会话。

要验证真实请求、回执和记录同步，可用[本机联调流程](../README.md#本机验证两端通信)，它与手机内置演示模式独立。

## 家庭账号对接

真实连接使用 HTTPS、UTF-8 JSON 和 `Authorization: Bearer <家庭账号令牌>`。令牌由团队后端发放，后端校验家庭成员与设备的授权关系。令牌、会话缓存和未提交草稿保留在当前 App 会话。真实提醒在页面主动刷新，手机后台推送需要单独的服务接入。

| 请求 | 数据 |
|---|---|
| POST /v1/devices/bind | 发送 `{"pairingCode":"家庭绑定码"}`，接收 `{"deviceId":"box-01"}` |
| GET /v1/devices/{id}/status | 读取 `online` |
| GET /v1/devices/{id}/plans | 读取 `revision`、`appliedRevision`、`plans` 和可选的 `timezone` |
| POST /v1/devices/{id}/plans | 提交 `baseRevision`、设备计划时区 `timezone` 和完整 `plans`，返回新版本和回执 |
| GET /v1/devices/{id}/events?days=30 | 读取 `items`，按 `at`（UTC ISO 时间）倒序显示 |
| GET /v1/devices/{id}/alerts | 读取已授权的 `items`，使用 `level` 和 `message` 渲染 |

计划格式沿用[平板端协议](../README.md)。后端应回传设备的 IANA 时区，旧接口省略时本版使用 `Asia/Shanghai`。每次提交前显示时区并要求确认。后端返回 409 或网络请求失败时保留当前草稿。`tabletRevision` 与 `revision` 一致表示平板已接收；`appliedRevision` 一致时显示「药箱固件已回执」。出药事件和已服药事件按源数据分别展示。
