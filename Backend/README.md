# 智能药箱后端

这个服务供平板端、子女端和 ESP32 共用。SQLite 持久化设备、计划、回执、记录、采样和关注提醒；应用使用各自的设备角色令牌。默认数据文件为 `Backend/data/pillbox.sqlite`，可通过 `PILLBOX_DB` 指定其他路径。需要 Node.js 24 及以上。首次启用本机 OCR，在 Backend 目录执行 `npm ci --ignore-scripts` 安装锁定版本的识别组件；安装后 OCR 可在无外网环境运行。

## 启动与连接

服务器维护者只需准备一次 HTTPS 地址。首次给家庭接入时，在 PowerShell 创建设备并分别生成两端的一次性安装链接：

```powershell
Set-Location E:/PillboxTablet/Backend
node admin.mjs create box-01 Asia/Shanghai
node admin.mjs invite box-01 tablet https://pillbox.example.com
node admin.mjs invite box-01 family https://pillbox.example.com
```

把域名改成已经部署好的后端地址。分别把命令输出的 `setup` 发给平板端和子女端用户。用户只在「设备」页粘贴一次并点「连接药箱」；以后打开 App 自动使用已保存的连接。安装码有效期为 24 小时，限指定角色和首次使用的安装实例。同一安装在有效期内可以重试。安装链接本身能授权设备，按私密信息发送。

如果地址固定，维护者可在打包时给两个 Android 工程设置环境变量 `PILLBOX_PUBLIC_URL`，或在 Gradle 命令附加 `-PpillboxServerUrl=https://pillbox.example.com`。这样用户只需要输入 `invite` 输出的 `code`，不需要完整链接。应用把 HTTPS 地址作为普通配置写入包，设备访问令牌在激活后由服务器签发，保存在 Android Keystore 加密的本机连接中。

`create` 仍会输出旧客户端配对资料和 `firmware` 令牌。新版 App 使用安装码；固件令牌只配置到 ESP32。管理员可用 `node admin.mjs credentials box-01` 查看凭证 ID，再用 `node admin.mjs revoke <凭证ID>` 撤销单个访问凭证，旧客户端的 `/v1/devices/bind` 仍可使用。新版激活走 `POST /v1/activate`，提交安装码、角色和此安装的随机标识，返回设备 ID 与访问令牌。
### HTTPS 部署

有可信证书和私钥时，直接用 Node 提供 HTTPS。证书需覆盖 App 填写的主机名，且手机与平板信任其签发机构。

```powershell
$env:PILLBOX_HOST = '0.0.0.0'
$env:PILLBOX_PORT = '8787'
$env:PILLBOX_TLS_CERT = 'D:/certs/fullchain.pem'
$env:PILLBOX_TLS_KEY = 'D:/certs/privkey.pem'
node server.mjs
```

管理员在生成安装链接或构建 App 时使用实际地址，例如 `https://pillbox.example.com:8787`。域名和文件路径请换成你的配置。可从测试设备访问 `/healthz` 检查 HTTPS 和网络是否通畅。

如果已有 Caddy／Nginx 等 HTTPS 反向代理，使用下面的启动方式，并把对应域名代理至 `127.0.0.1:8787`。代理和 Node 进程要在同一台主机。建议启用进程守护、访问频率限制，并保护和备份 SQLite 数据。SQLite 正在运行时使用一致的数据库备份，或停服务后备份。

```powershell
$env:PILLBOX_HOST = '127.0.0.1'
$env:PILLBOX_REVERSE_PROXY = '1'
node server.mjs
```

启动前请保持配置中只使用对应方案。平板与子女端的计划、记录、样本和提醒路由与[主 README](../README.md#团队后端接口)一致。连接同一设备后，子女端提交计划，平板拉取并回执；平板上传人工服药确认后，子女端刷新记录即可查看。

## ESP32 接口

固件请求使用 `Authorization: Bearer <firmware 令牌>`。以下路径均以 `/v1/devices/{deviceId}` 为前缀。

| 方法和路径 | 数据 |
|---|---|
| POST /heartbeat | 正文 `{"provisioningState":"online"}`。返回当前 `revision`。建议每 30 秒上报；超过 120 秒没有心跳，App 显示离线。 |
| GET /plans | 返回完整计划、版本和时区。发现新版本后拉取，固件校验并保存。 |
| POST /plans/firmware-receipt | 正文 `{"revision":"已保存并应用的版本"}`。平板接收回执与此字段独立。 |
| POST /events | `{"items":[...]}`；每项含 `id, at, name, planId, executionId, bay, type, result`，可选 `faultCode`。类型包括 `dispensed / taken / missed / fault`。 |
| POST /samples | `{"items":[...]}`；每项含 `id, at, metric, value, unit, source`。支持 `spo2/%`、`heartRate/bpm`、`weight/g`。可选 `quality` 若填写应为 `valid`。 |

事件和采样最多每批 100 条。日期为 UTC ISO 8601，重传用原 ID 和同一正文。计划更新、平板回执和固件回执都校验版本。相同 ID 但内容冲突会返回 409。历史接口默认返回近 30 天最新 1,000 条，趋势点最多 500 条。

普通设备拒绝启用自动出药的生效计划。完成机构、药格映射、时间和重传策略的空箱验证后，可由管理员在创建设备时加 `--enable-auto-dispense` 开启该能力。服务器保存计划并等待固件拉取，不通过 RainMaker 直接驱动电机。现有 BOX-3 所用固件需要实现上表的 HTTPS 心跳、拉取、回执与上报；RainMaker 手动面板仍是独立入口。

## 关注提醒、AI 和 OCR

通过后台管理员命令发布经过审核的关注提醒。已绑定的两个 App 可读取，平板可按原有设置查询通知。

```powershell
node admin.mjs alert box-01 attention '请查看近期服药记录'
```

平板通过 `POST /v1/ocr` 将确认后的 JPEG 发送到本服务，由本机 Tesseract.js 识别简体中文和英文。照片在内存处理，服务不会存照片，也不会发送到第三方。待识别图像限制为 4 MiB，并按图像尺寸和请求数限流。缺少本地识别依赖时返回 503。

心情周报默认根据用户自评生成统计摘要。若接 AI，可设置 `PILLBOX_PROVIDER_URL` 与 `PILLBOX_PROVIDER_TOKEN` 指向可信 HTTPS 服务。模型服务接受 `POST /chat`（输入 `text`，返回 `reply`）和 `POST /mood/weekly`（输入日期分数与趋势中位数，返回 `summary`）。未配置模型时聊天返回 503。AI 结果作为文字显示，分级与出药接口不接受模型输出。
本地验证命令为 `node --test`，覆盖令牌隔离、配对、计划版本、固件和平板回执、记录去重、数据持久化和提醒。
