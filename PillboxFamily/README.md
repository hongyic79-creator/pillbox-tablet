# 智能药箱子女端

手机端用于远程查看家人的药箱状态、服药记录和家庭关注提醒，以及维护日常用药计划。应用 ID 为 `com.pillbox.family`，可与平板端同时安装。

## 打开与连接

用 Android Studio 打开 `E:/PillboxTablet/PillboxFamily`（从 GitHub 克隆后打开仓库下的 `PillboxFamily`），使用 Gradle JDK 17 或 21、Android SDK 35。最低系统版本为 Android 8.0。运行后在「设备」页输入安装码或粘贴管理员给的完整安装链接，再点「连接药箱」。重新打开 App 会自动恢复连接。

计划和记录互通见[两端联调流程](../README.md#两端真实设备联调)。服务启动和令牌签发见[后端部署说明](../Backend/README.md)。

## 从子女端新增用药计划

绑定后打开「计划」，App 自动读取当前版本。选择「新增计划」，填写时间、药品、剂量和药格，点「保存草稿」，再点「提交计划」。服务器版本检查仍会保留，避免覆盖别人刚提交的更改。

没有固件时仍可新增仅提醒的计划并在平板拉取。子女端的「平板已接收」表示 App 已保存计划。固件接收状态由独立回执显示。
## 家庭账号对接

真实连接使用 HTTPS、UTF-8 JSON 和 `Authorization: Bearer <家庭账号令牌>`。令牌由团队后端在激活时签发并在设备上加密保存。未提交草稿保留在当前 App 会话。真实提醒在页面主动刷新，手机后台推送需要单独的服务接入。

| 请求 | 数据 |
|---|---|
| POST /v1/activate | 用安装码和本机安装标识激活，接收设备 ID 与令牌 |
| GET /v1/devices/{id}/status | 读取 `online` |
| GET /v1/devices/{id}/plans | 读取 `revision`、`appliedRevision`、`plans` 和可选的 `timezone` |
| POST /v1/devices/{id}/plans | 提交 `baseRevision`、设备计划时区 `timezone` 和完整 `plans`，返回新版本和回执 |
| GET /v1/devices/{id}/events?days=30 | 读取 `items`，按 `at`（UTC ISO 时间）倒序显示 |
| GET /v1/devices/{id}/alerts | 读取已授权的 `items`，使用 `level` 和 `message` 渲染 |

计划格式沿用[平板端协议](../README.md)。后端应回传设备的 IANA 时区，旧接口省略时本版使用 `Asia/Shanghai`。每次提交前显示时区并要求确认。后端返回 409 或网络请求失败时保留当前草稿。`tabletRevision` 与 `revision` 一致表示平板已接收；`appliedRevision` 一致时显示「药箱固件已回执」。出药事件和已服药事件按源数据分别展示。
