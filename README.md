# NekoMusic Fetch Plugin

[![Java 27+](https://img.shields.io/badge/Java-27%2B-2f8f9d)](https://openjdk.org/)
[![Maven](https://img.shields.io/badge/Build-Maven-c71a36)](https://maven.apache.org/)
[![License](https://img.shields.io/badge/License-AGPL--3.0-blue)](LICENSE)

NekoMusic 第三方下载插件。站内曲库没有匹配结果时，按 **Apple Music → 网易云音乐 → QQ 音乐** 顺序取链、下载与获取歌词，并完成歌词处理、内容过滤和入库。

> 关键词：NekoMusic 插件、Fetch Plugin、第三方下载、Apple Music 下载、网易云音乐下载、QQ 音乐下载、歌单导入、歌单补全、音乐插件、Java 插件、Maven、歌词清理。

## 功能

- 站内未命中时自动获取第三方曲目。
- 支持 Apple Music、网易云音乐与 QQ 音乐下载源；Apple Music 优先级最高。
- 支持 Apple ID + 双重认证（2FA）后台原生登录，自动保存和刷新 `media-user-token`，无需手动复制 Cookie。
- Apple Music 账号卡片展示订阅状态、订阅到期时间、账号地区、账号标识与社交资料。
- Apple Music 原生登录后优先获取杜比全景声（Dolby Atmos / E-AC-3），不可用时依次降级 Hi-Res 无损 / 无损 ALAC，再无可用档位时回退网页播放 256 kbps AAC（Widevine + FFmpeg 解密）。
- Apple Music 歌词优先使用简体中文：中文歌曲主歌词为简中且译文留空，非中文歌曲主歌词保留原文、译文行显示简中；保留 TTML 逐字时间与独立背景和声行。
- Apple Music 缺歌词时依次回退网易云、QQ 歌词；Apple Music 不可用时整首回退网易云 → QQ。
- 支持扫码登录与登录凭据保存。
- QQ 音乐账号卡片展示 VIP/SVIP、会员等级、音乐等级、关注/粉丝、歌单数与个性签名。
- 支持网易云账号、歌单、专辑、歌手、评论、榜单、推荐和云盘等接口能力，便于后续扩展。
- 提供独立「网易云」后台页，可搜索歌曲、专辑、歌单和歌手，查看推荐、榜单、歌词与评论。
- 支持优先音质、HTTP 超时和并发数配置。
- 网易云音乐与 QQ 音乐均从 Hi-Res 开始向下逐级降级，不再尝试母带 / 臻品等更高档位。
- 下载前检查运行环境剩余存储空间。
- 下载前按歌名、歌手、专辑执行内容过滤。
- 支持普通 LRC、富歌词和字级歌词。
- 自动清理平台版权声明、翻译水印和 AI 字幕广告。
- 通过宿主入库服务完成音频校验、去重、落盘与索引刷新。

## 兼容性

| 项目 | 要求 |
| --- | --- |
| 运行环境 | NekoMusic 插件运行时 |
| 插件 API | `apiVersion: 1` |
| Java | 27+ |
| 构建 | Maven 3.9+ |

## 构建

```bash
mvn -B package
```

产物：

```text
target/fetch.jar
```

也可以直接运行测试：

```bash
mvn -B test
```

## 安装

1. 构建或获取 `fetch.jar`。
2. 在管理入口的「插件管理」上传 JAR。
3. 启用插件。
4. 进入「插件 / 第三方下载」配置账号、下载参数和内容过滤。

## 插件设置

- 账号与下载：集中管理 Apple ID 原生登录、Apple Music 补充令牌、网易云账号、QQ 账号与下载参数。
- 网易云浏览：独立分页搜索歌曲、专辑、歌单、歌手，并提供推荐、榜单快捷入口和详情面板。
- Apple Music：启用状态、Apple ID + 2FA 登录、手动令牌兼容入口、曲库地区和下载优先级。
- 网易云音乐：启用状态、扫码登录、账号等级/听歌数/关注数/VIP 到期时间、优先音质、超时、并发数。
- QQ 音乐：启用状态、扫码登录。
- 内容过滤：每行一个关键词，命中后不会从第三方来源下载入库。

## 网易云接口能力

客户端使用运行时协商的请求通道，不把临时密钥写入配置或数据表：

- `WEAPI`：账号、用户、歌单、专辑、歌手、歌词、评论等常规接口。
- `EAPI`：音质链接、新版歌词、部分登录态操作。
- `XEAPI`：游客注册和需要反爬封装的接口。
- `NEAPI`：搜索、发现等需要压缩加密通道的接口；配置按服务端下发的有效期在内存中刷新，并发请求共用同一次刷新。

`NeteaseApiFacade` 提供了后续业务可直接复用的门面方法，覆盖：

- 账号状态、用户资料、听歌排行、关注关系、云盘。
- 搜索、热搜、搜索建议、每日推荐、个性化推荐、新歌与榜单。
- 登录后读取我的歌单、收藏歌单、我喜欢的音乐、听歌排行和音乐云盘。
- 歌曲详情、播放地址、下载地址、普通歌词、逐字歌词、相似歌曲、歌曲百科。
- 歌单读取与维护、专辑读取与收藏、歌手详情、歌曲、专辑、MV 和相似歌手。
- 歌曲、专辑、歌单评论及评论操作。

门面统一返回 `JsonNode`，保留网易云响应字段的弹性；登录 Cookie 只由插件设置表保存，
匿名令牌、xeapi 公钥和 neapi 配置均为进程内存状态，不落盘、不输出到日志。

## Apple Music 说明

Apple Music 原生会话会优先通过 `amcore-hiro-go` 获取 **杜比全景声（Dolby Atmos / E-AC-3）**，
不可用时依次降级 **Hi-Res 无损（最高 24-bit/192kHz）→ 无损 ALAC**；
没有可用原生档位时，回退 Apple Music 网页播放的 256 kbps AAC（`webPlayback` → `28:ctrp256` HLS
→ Widevine 许可证），再由本机 `FFmpeg` 解密为普通 M4A 入库。需要：

- 有效的 Apple Music 订阅；
- 在插件「账号与下载 → Apple Music」点击 **Apple ID 登录**，输入 Apple ID、密码和双重认证验证码；
- 若需要 AAC 回退或使用手动令牌，运行环境需可执行 `ffmpeg`（或通过 `FFMPEG_PATH` 指定路径）。

Linux x64 后端已内置 `amlogin` 登录助手，登录会话由 `amcore-hiro-go` 保存在插件数据目录，
密码和验证码不落盘、不写入日志。若部署在不支持原生登录的平台，仍可通过「改用手动令牌」粘贴
`media-user-token` 作为兼容入口。

Apple Music 搜索、歌词和音频全部走 Apple 官方域名；歌词接口返回的 TTML 会转换成宿主的 `neko-v1` 富歌词格式。
系统存在简体中文翻译时，中文歌曲会优先使用简体中文作为主歌词并清空译文，非中文歌曲保留原文并把简体中文放入译文行；
TTML 中的背景和声会保留为宿主可识别的独立背景行，同时避免主歌词行时间重叠。

## 目录结构

```text
src/main/java/com/claude/fetch/          插件生命周期、接口和下载流程
src/main/java/com/claude/fetch/client/   网易云 / QQ 音乐客户端与接口门面
src/main/java/com/claude/fetch/util/     歌词解析、清理、网络工具
apple-helper/                            Apple ID + 2FA 原生登录助手源码（Go）
src/main/resources/neko-plugin.json      插件清单
src/main/resources/web/                  插件设置页
src/test/                                单元测试
```

## 数据表

插件使用独立表 `fetch_settings`：

```sql
CREATE TABLE IF NOT EXISTS fetch_settings (
  setting_key VARCHAR(191) NOT NULL PRIMARY KEY,
  setting_value MEDIUMTEXT NOT NULL,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
```

主要设置键：

```text
netease_search_fill.enabled
netease_search_fill.cookie
netease_search_fill.quality
netease_search_fill.http_timeout_seconds
netease_search_fill.max_parallel_fills
apple_music_search_fill.enabled
apple_music_search_fill.media_user_token
apple_music_search_fill.storefront
qq_search_fill.enabled
qq_search_fill.cookie
content_filter.blacklist
```

## 安全说明

- 插件运行在受信任 Java 插件环境中，只安装来源可信的 JAR。
- 登录凭据仅保存在插件设置表中。
- Apple Music 凭据仅用于向 Apple Music 官方接口换取播放与歌词权限，不输出到日志。
- 插件设置接口需要管理员身份。
- 下载前会执行存储容量检查和内容过滤。

## License

AGPL-3.0. See [LICENSE](LICENSE).
