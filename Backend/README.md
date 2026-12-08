# 智能药箱后端

这个服务供平板端、子女端和 ESP32 共用。SQLite 持久化设备、计划、回执、记录、采样和关注提醒；应用使用各自的设备角色令牌。默认数据文件为 `Backend/data/pillbox.sqlite`，可通过 `PILLBOX_DB` 指定其他路径。需要 Node.js 24 及以上，无需安装 npm 依赖。

## 启动与连接

先在 PowerShell 创建一台业务设备，命令打印三份凭证。凭证只在生成时明文输出，请分别交给对应使用者。

```powershell
Set-Location E:/PillboxTablet/Backend
node admin.mjs create box-01 Asia/Shanghai
```

- `tablet` 的令牌和绑定码填到平板 App 的「设备」页。先保存后端设置，再绑定。
- `family` 的令牌和绑定码填到子女 App 的「设备」页。绑定过的令牌可省略绑定码重新连接。
- `firmware` 的令牌只配置在 ESP32。不同设备要使用不同凭证。
- 首次绑定码有效期为 24 小时，与相应令牌和角色配套。每个子女账号可以单独发令牌，用 `node admin.mjs issue box-01 family`。丢失令牌时用 `node admin.mjs revoke <凭证ID>` 撤销，再签发新令牌。

### HTTPS 部署

有可信证书和私钥时，直接用 Node 提供 HTTPS。证书需覆盖 App 填写的主机名，且手机与平板信任其签发机构。

```powershell
$env:PILLBOX_HOST = '0.0.0.0'
$env:PILLBOX_PORT = '8787'
$env:PILLBOX_TLS_CERT = 'D:/certs/fullchain.pem'
$env:PILLBOX_TLS_KEY = 'D:/certs/privkey.pem'
node server.mjs
```

两端填入实际地址，例如 `https://pillbox.example.com:8787`。域名和文件路径请换成你的配置。可从测试设备访问 `/healthz` 检查 HTTPS 和网络是否通畅。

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

心情周报默认直接根据真实自评分生成统计摘要。启用 AI 和 OCR 时，通过 `PILLBOX_PROVIDER_URL` 与 `PILLBOX_PROVIDER_TOKEN` 指向你自己的可信 HTTPS 服务。接口接受 POST JSON，分别为 `/chat`（输入 `text`，返回 `reply`）、`/ocr`（输入 JPEG 类型与 Base64，返回 `text`）、`/mood/weekly`（输入日期分数与趋势中位数，返回 `summary`）。转发内容不含设备令牌与设备 ID。聊天和 OCR 未配置提供方时返回 503。AI 结果作为文字显示，分级与出药接口不接受模型输出。

本地验证命令为 `node --test`，覆盖令牌隔离、配对、计划版本、固件和平板回执、记录去重、数据持久化和提醒。
