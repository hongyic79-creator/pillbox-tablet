# 智能药箱平板端

本仓库包含两个独立 Android 工程。根目录为智能药箱平板端；手机端请打开 [智能药箱子女端](PillboxFamily/README.md)。

这是部署在 vivo Android 平板上的原生应用工程。可用宽度达到 760dp 时采用侧栏，首页和心理周报使用双栏；窄屏使用可横滑导航和单列内容。平板提供麦克风、摄像头、通知和屏幕。ESP32-S3-BOX-3 控制药箱内部硬件。照片中的 DOCK 和 SENSOR 是扩展附件，不能据此确定电机、称重芯片、血氧仪协议或 GPIO 分配。

## 打开工程与联调

1. Android Studio → Open → 选择 E:\PillboxTablet。使用 AGP 8.7.3、Gradle 8.9、Gradle JDK 17、Android SDK Platform 35。工程自带 Gradle Wrapper，首次同步会下载 Gradle 8.9 和 Android 构建依赖。local.properties 指向本机现有 SDK；换电脑时按 Android Studio 的提示更新该路径。
2. 用 USB 调试连接 vivo 平板，在 Android Studio 中选择平板并点 Run。基础运行需要 Android 8.0。通知、麦克风按首次使用授予。建议横屏测试。
3. 先在「用药计划」添加一个平板提醒，或在「心理周报」录入一条心情。实际通知时间受 vivo 的省电与 Android 调度影响。系统识别服务可能使用其自身的联网能力。
4. 在「设备」使用 RainMaker 空箱联调入口检查现有 BOX-3。使用已绑定该设备的 REST 邮箱账号，选择设备、读参数，再测试药格与提醒开关。
5. 团队后端就绪后，填 HTTPS 地址和访问令牌，保存，再输入设备绑定码。ESP32 的初次 Wi-Fi 入网需要固件已支持的配网方式；本工程提供平板 Wi-Fi 设置入口、后端绑定与设备状态查询。Wi-Fi 设置只连接平板。固件团队需要提供实际的 BLE/SoftAP 配网协议、凭证交换方式和已知支持的流程，才能把 ESP32 初配网并入 App。


## 本机验证两端通信

这个联调服务只监听电脑回环地址，数据保存在进程内，重启后会清空。请使用虚构的用药计划和记录。它提供两端互通所需的计划、平板回执与人工记录接口，设备状态显示为固件离线，不向 ESP32 下发指令。

1. 在仓库根目录运行 `node tools/sync-demo.mjs`。在 Android Studio 分别用 Debug 配置运行两个工程。
2. 让测试设备访问本机服务。只有一台模拟器时运行 `adb -e reverse tcp:8787 tcp:8787`，然后在该模拟器切换两个 App；若有两个设备，对每台分别执行 `adb -s <设备序列号> reverse tcp:8787 tcp:8787`。如未配置 adb 命令，本机使用 `D:\android\sdk\platform-tools\adb.exe`。
3. 两端都填 `http://127.0.0.1:8787`。平板端令牌 `demo-tablet-token`、绑定码 `TBL-DEMO`，子女端令牌 `demo-family-token`、绑定码 `FAM-DEMO`。两端均应绑定到 `demo-box`。
4. 子女端打开「计划」，拉取版本后新增并提交。平板端打开「用药计划」→「拉取远程计划」，保存计划后会发送平板回执。子女端再拉取即可看到「平板已接收 · 等待药箱固件回执」。
5. 平板端打开「记录与趋势」，手动确认一项服药，再点「上传人工服药记录」。子女端打开「记录」→「读取设备记录」，应看到「平板人工确认」。

### 真正部署时的接口补充

正式构建仍使用 HTTPS。支持平板回执的团队后端在计划 GET/POST 结果中提供 `tabletSync: true`、`tabletRevision` 与 `timezone`。旧接口仍可用来拉取和提交计划。 `appliedRevision` 专用于药箱固件回执。

- `POST /v1/devices/{id}/plans/tablet-receipt` 接收平板的 `{"revision":"…"}`，返回 `{"tabletRevision":"…"}`。需要平板角色权限。服务端只接受当前版本，冲突时返回 409。收到回执后在计划响应返回相同版本。
- `POST /v1/devices/{id}/events/manual` 接收平板的 `{"items":[...]}`，每项含 `id, at, name, planId, type:"taken", source:"manual"`，每批最多 100 条。服务端校验设备与平板角色，以设备和事件 ID 去重，重复提交仍返回已确认数量。响应 `{"accepted":条数}`。子女端通过原 GET /events 接口查看这些记录。
- 调试版只对 `127.0.0.1` 放开 HTTP。局域网和互联网联调使用可信 HTTPS 后端及各自授权令牌。
## 当前可用范围

| 功能 | 工程提供 |
|---|---|
| 定时提醒 | 平板本地每日提醒、通知和重启后重排。同一到期时刻发通用提醒，打开 App 查看计划。 |
| 自动出药、远程计划 | 计划包含自动出药选项。可从服务器拉取计划、带版本同步到 BOX-3，在界面显示是否有固件回执。实际定时驱动、限位及去重由固件和后端实现。现有 RainMaker 联调入口提供空箱手动控制。 |
| 服药记录与图表 | 本地人工确认、设备事件增量合并、近 7 天记录柱状显示。绑定后的新人工确认可通过上传入口同步至支持该接口的后端。统计按记录计数，人工确认与设备事件可能对应同一次用药。 |
| 历史状态与基线 | 保存设备采样与手录血氧；后端返回近 7 天与前 28 天基线及折线点。 |
| 语音与大语言模型 | vivo 麦克风 → Android 系统识别 → 可编辑文本。点发送后向团队后端请求文本回复，回复只显示为文字。 |
| 心理健康 | 每日 1–5 分自评、离线 7 天周报、前 28 天个人基线、规则分级提醒；确认后可请求 AI 解读。 |
| 分级通知 | 本地保存自评时可弹出分级通知。已配置后端时前台每分钟查询；可选择启用加密令牌后的后台周期查询（系统计划最短约 15 分钟）。实时推送仍需接入团队选定的推送渠道及 vivo 设备配置。 |
| 图像转文字 | 调起平板相机拍照，经用户确认后上传缩放的 JPEG 到 OCR 后端。 |
| 扩展血氧仪 | 手工录入和服务端采样接口。直连蓝牙或 USB 需确定血氧仪型号、协议、单位和配对方式。 |

## 现有 RainMaker 接口

该部分直接复用 E:\testapp 的已知实现。HTTPS 基址为 `https://api.rainmaker.espressif.com/v1`，登录后使用 `Authorization: Bearer <accesstoken>`，401 时使用刷新令牌重新登录并重试一次。

| 请求 | App 发出 | App 读取 |
|---|---|---|
| POST /login | `{"user_name":"邮箱","password":"密码"}` 或 `{"refreshtoken":"…"}` | `accesstoken`、`refreshtoken` |
| GET /user/nodes | 无正文 | `{"nodes":["node_id"]}` |
| GET /user/nodes/status?node_id=… | 查询中的设备 ID | `connectivity.connected` |
| GET /user/nodes/params?node_id=… | 查询中的设备 ID | `Medication_Plan` 及固件公布的参数 |
| PUT /user/nodes/params?node_id=… | `{"Medication_Plan":{"Open_Box":3}}`；或其中的 `"药盒开关":true`；或 `"Notify_User_One":true`、`"Notify_User_Two":false` | HTTP 状态；参数回读；实物动作需现场确认 |

RainMaker 的 `node_id` 由团队后端映射到业务 `deviceId`。旧联调的 0–7 是固件原始档位；远程计划的物理药格约定 1–7。团队需要确认档位 0 的动作及档位到实际药格的映射。

## 团队后端接口（待实现的对接约定）

下列接口由本 App 发起。HTTPS + JSON UTF-8，认证头 `Authorization: Bearer <token>`。平板不持有模型 API Key。时间戳使用 UTC ISO 8601（如 `2026-12-04T07:00:00Z`）。业务 ID 为稳定的非空字符串，事件 ID 在账号范围内全局唯一；设备 ID 来自绑定。成功返回 JSON，失败用 4xx/5xx，版本冲突用 409；建议错误体 `{"code":"REVISION_CONFLICT","message":"请重新拉取计划"}`。地址可以含服务前缀。

### 绑定、状态和计划

| 请求 | App 发出 | 后端返回 |
|---|---|---|
| POST /v1/devices/bind | `{"pairingCode":"设备绑定码"}` | `{"deviceId":"box-01"}`；后端校验短时、一次性绑定码与账号归属 |
| GET /v1/devices/{deviceId}/status | 无正文 | `{"online":true,"provisioningState":"online"}`；配网状态建议值 `unprovisioned / connecting / online / failed` |
| GET /v1/devices/{deviceId}/plans | 无正文 | `{"revision":"r4","appliedRevision":"r3","plans":[...]}`；空计划也需返回初始 `revision` |
| POST /v1/devices/{deviceId}/plans | `{"baseRevision":"r4","timezone":"Asia/Shanghai","plans":[...]}` | 同 GET，含保存后新版本；设备未确认时继续显示旧 `appliedRevision` |

计划对象示例：

```json
{"id":"plan-id","time":"08:00","name":"演示药品","dose":"演示说明","bay":2,"enabled":true,"autoDispense":false}
```

每项每天按 `timezone` 的 `time` 执行。剂量说明用于显示，电机动作参数由固件按已校验的药格配置决定。后端应校验账号授权、版本、时区、重复药格与设备能力，并把完整计划下发。固件保存成功后回传业务设备 ID 和已生效版本；后端据此更新 `appliedRevision`。固件应以设备、计划 ID 和计划时刻生成唯一执行 ID，断网或重启后仍能去重；错过的执行不自动补发。机构未确认、卡阻、低电量等需上报真实结果。同一时刻多个药格的动作排队由固件负责。

### 设备记录、采样与基线

| 请求 | App 发出 | 后端返回 |
|---|---|---|
| GET /v1/devices/{deviceId}/events?days=30 | 近 30 天 | `{"items":[{"id":"evt-1","at":"2026-12-04T00:00:00Z","type":"taken","name":"演示药品","source":"device","planId":"plan-id"}]}` |
| GET /v1/devices/{deviceId}/samples?days=30 | 近 30 天 | `{"items":[{"id":"s-1","at":"2026-12-04T00:00:00Z","metric":"spo2","value":97,"unit":"%","source":"oximeter"}]}` |
| GET /v1/devices/{deviceId}/trends?metric=spo2&days=7&baselineDays=28 | 指标与时间窗口 | `{"currentMean":97,"baselineMean":96.5,"points":[{"at":"2026-12-04T00:00:00Z","value":97}]}`；缺失均值为 null，点按时间升序 |

固件到后端至少上报 `deviceId, id, at, type, planId, executionId, bay, result`，可选 `faultCode`。建议事件类型 `dispensed / taken / missed / fault`；出药成功只能上报 `dispensed`，有实际取药证据或人工确认后才有 `taken`。血氧来源上传 `deviceId, id, at, metric, value, unit, source`，可增加 `quality`；设备无有效信号时不送伪造零值。基线约定为当前 7 天之前的独立 28 天窗口，按有效测量聚合。固件上行的 MQTT topic、QoS 和鉴权方式需与固件团队定稿。

### 助手、OCR、周报及提醒

| 请求 | App 发出 | 后端返回 |
|---|---|---|
| POST /v1/chat | `{"deviceId":"box-01","text":"用户输入或语音转写"}` | `{"reply":"文字回复"}` |
| POST /v1/ocr | `{"contentType":"image/jpeg","imageBase64":"…"}` | `{"text":"识别文字"}` |
| POST /v1/mood/weekly | `{"deviceId":"box-01","timezone":"Asia/Shanghai","days":7,"entries":[{"date":"2026-12-04","score":4,"source":"self"}],"trend":{"method":"daily-median-v1","level":"INSUFFICIENT","recentDays":1,"baselineDays":0,"recentMedian":4.0,"baselineMedian":null}}` | `{"summary":"周报正文"}` |
| GET /v1/devices/{deviceId}/alerts | 已绑定设备 ID | `{"items":[{"id":"alert-1","level":"attention","message":"建议查看本周自评记录"}]}` |

提醒级别约定 `info / attention / urgent`。服务端负责分级、授权及去重；建议由人工审阅高等级提示。等级用于展示和通知优先级，不表示诊断。确认后可发送近 7 天的日期与分数和基线汇总，用于生成文字解读。摄像头照片发送前需确认；发送后的本地缓存删除，服务端需明确保存期限和访问控制。模型回答不会触发出药或更改计划。

常规团队令牌保存在当前会话；主动开启后台提醒后，令牌以 Android Keystore 加密保存在平板，关闭后删除。生产环境应下发仅可读提醒的短期凭证、完善账号退出与审计，并由固件安全机制和实体空箱测试验证所有运动功能。

## 心情趋势设计

- 自评记录以平板本地日期聚合，同一天只计最新的 1–5 分。以往仅有文字标签的记录保留可查看，不推算分数。今天及前 6 天为本周窗口；在它之前的独立 28 天为个人基线窗口。漏记保留为空。
- 取两窗的中位数，至少需要本周 3 天和基线 7 天。相差至少 1 分且本周更低，或最近连续 3 天有 1–2 分记录时，进入「建议多留意」；两项同时满足时显示「建议联系信任的人」。同一等级每天最多出现一次本地通知，锁屏通知不显示个人分数。其余情况分别显示记录积累中或继续记录。
- 阈值是产品原型规则，用于讨论和回顾；临床用途需要独立验证。服务端 AI 接口只负责解释已经算好的趋势与记录覆盖率。建议后端限制其输出范围，不让模型改分级、推断病名或给出用药建议。
- 设计借鉴个体纵向建模的研究思路和「先计算、再生成解释」的模式。本工程使用透明规则，不复用论文中的模型权重和准确率。参考 [Personalized mood prediction from patterns of behavior collected with smartphones](https://www.nature.com/articles/s41746-024-01035-6) 与 [Personalised modelling of routine variability and affective states](https://doi.org/10.1038/s41746-025-01979-3)。