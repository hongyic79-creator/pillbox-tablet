# 小禾实时对话

平板调试版只向已配对的小禾服务提交聊天内容。没有连接时保留输入并提示未发送。正式构建仍使用药箱后端的 /v1/chat。调试通道不负责平板闹钟或硬件出药。

## 开始联调

需要 Node.js 24、已安装 debug APK 的设备，以及服务负责人确认的有效 HTTPS 地址。配置文件保存在仓库外，包含 baseUrl、user_id、token，每行一项，等号分隔。地址须与配置文件一致且末尾不带斜杠。仅使用虚构测试内容。

在项目根目录打开 PowerShell，按设备列表和实际配置替换参数。

```powershell
$env:ADB='D:\android\sdk\platform-tools\adb.exe'
& $env:ADB devices
node Backend/xiaohe.mjs emulator-5554 "配置文件完整路径" "https://已核实的域名"
```

出现 Xiaohe ready live 后保持进程运行，重新进入「和康康聊一聊」，输入「你好」并发送。收到回复后可继续追问。结束对话会尝试删除当前会话。停止电脑端服务按 Ctrl+C。

## 排查

- 启动和每次发消息前先匿名检查 /health，要求返回 ok 和 smartbox-product。502 或 No tunnel here 表示需检查服务端隧道，获取新地址和匹配配置。此时不会发出令牌。
- 401 或 403 时请核实测试账号和令牌。404 时重新描述问题。发送后超时请先核对提醒状态，避免重复创建。
- 设备断开重连后，如电脑端进程仍在运行，执行以下命令恢复映射并重新打开聊天页。

```powershell
& $env:ADB -s emulator-5554 reverse localabstract:pillbox_xiaohe tcp:18812
```
