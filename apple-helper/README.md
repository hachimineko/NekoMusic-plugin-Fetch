# Apple ID 登录助手

供 NekoMusic Fetch 插件后台执行 Apple ID + 双重认证（2FA）登录的轻量原生助手。

它只依赖 `github.com/SyngUp/amcore-hiro-go` 的认证与 `media-user-token` 能力，
不包含播放器或音频解码逻辑。登录会话保存在插件数据目录，密码与验证码不落盘、不写入日志。

## 构建 Linux x64

```bash
cd apple-helper
GOTOOLCHAIN=auto CGO_ENABLED=0 GOOS=linux GOARCH=amd64 \
  go build -trimpath -ldflags='-s -w' -o ../src/main/resources/apple/bin/amlogin-linux-amd64 .
```

## 协议

进程启动后先从 stdin 读取一行 JSON 配置：

```json
{"stateDir":"/path/to/plugin/apple-auth"}
```

之后使用 JSONL 请求/响应：

```json
{"id":1,"method":"status"}
{"id":2,"method":"login_start","params":{"username":"user@example.com","password":"..."}}
{"id":3,"method":"login_verify","params":{"loginId":"...","code":"123456"}}
{"id":4,"method":"token","params":{"refresh":false}}
{"id":5,"method":"logout"}
{"id":6,"method":"download","params":{"adamId":"1783644604","output":"/tmp/song.m4a","qualities":["atmos","hires","lossless"]}}
```

日志输出到 stderr，响应输出到 stdout。
