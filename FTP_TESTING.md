## FTP / FTPS 本地集成测试

在仓库中以真实的 rclone FTP 后端、pyftpdlib 本地服务器及项目 `serve restic` RC 通道测试浏览、登录、初始化、写入、读取、HTTP Range、列表及删除；覆盖普通 FTP、显式和隐式 FTPS（自签名证书被拒、手动允许后成功），并运行实际 Restic `init / backup / restore / check`，逐字比较恢复后的文件内容；另外覆盖坏密码、匿名登录、UTF-8 目录名和 HTTP 鉴权。所有数据仅在临时目录，自动清理；不连接外部服务。

```bash
apk add go gcc musl-dev py3-pyftpdlib py3-openssl restic
export GOTOOLCHAIN=auto
cd app/librclone
TMPDIR=/tmp GOMAXPROCS=2 go test -mod=readonly -p=2 -c -o /tmp/librclone-ftp.test .
cd ../..
TMPDIR=/tmp python3 scripts/test-ftp-backend.py --rpc-executable /tmp/librclone-ftp.test
```

如在支持 Go `c-shared` 的原生 Linux 开发机，另可先编共享库，再把其路径作为脚本参数测试导出的 C ABI（不经过 Rust/JNI）：

```bash
cd app/librclone
go build -buildmode=c-shared -o /tmp/librclone-ftp.so .
cd ../..
python3 scripts/test-ftp-backend.py /tmp/librclone-ftp.so
```

### 当前验证边界

- 基线：CCCC-L/LiBackupNext 1.7.3，提交 `c9194942f3bb10c0bd78dd88326c09b1e714cbdb`。
- Android/PRoot 上以 Go 1.26 原生测试进程运行，三种模式的真实服务器操作与 Restic 0.17.3 往返均通过。
- 此测试验证 rclone 的远程仓库传输兼容性；不代表应用内 rustic 引擎、Rust JNI、Compose UI 或 root 服务已完成真机验证。
- 当前沙盒 JVM 启动报 `Failed to mark memory page as executable`，Kotlin/JUnit 单测已提供但未执行成功；需要在标准 JDK 21 开发机或 CI 上运行。
- Linux `c-shared` 的 Python dlopen 测试在当前 PRoot 加载阶段崩溃，因此采用原生 Go 进程复测。Android NDK 产物仍需独立构建验证。
- 暂不接受 IPv6 字面量：rclone v1.76.0 FTP 控制连接使用 `host + ":" + port`，不能可靠处理裸 IPv6。可使用域名或 IPv4。
- 保留原项目 Rust 桥接及 HTTP Basic Auth 传参，未更改已有备份格式和存储迁移逻辑。

### 配置建议

新增仓库选 `FTP / FTPS`；地址仅填 `nas.example:21`，目录使用原有文件夹选择器。显式 FTPS 默认 21、隐式 FTPS 默认 990；实际以服务器设置为准。`ftps://` 地址必须选择相应 TLS 模式，不会静默降级成明文 FTP。普通 FTP 仅用于可信局域网，公网优先使用 FTPS 或已有 SFTP。

匿名服务器必须允许创建、写入和删除，才能作为备份仓库；仅能浏览不代表能够备份。自签名证书可临时手动跳过校验，但会失去服务器身份验证。被动连接还需服务器放行相应数据端口，必要时使用禁用 EPSV 的兼容开关。

### 复用来源

- rclone FTP 官方后端：https://github.com/rclone/rclone/tree/v1.76.0/backend/ftp
- rclone FTP 配置说明：https://rclone.org/ftp/
- rclone Restic 服务：https://github.com/rclone/rclone/tree/v1.76.0/cmd/serve/restic
- rclone 复用的 FTP 客户端：https://github.com/jlaffaye/ftp

FTP 协议和传输均复用上述现有实现；新增代码仅承担应用配置、注册和测试。
