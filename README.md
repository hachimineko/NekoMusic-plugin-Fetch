# NekoMusic Fetch Plugin

[![Java 27+](https://img.shields.io/badge/Java-27%2B-2f8f9d)](https://openjdk.org/)
[![Maven](https://img.shields.io/badge/Build-Maven-c71a36)](https://maven.apache.org/)
[![License](https://img.shields.io/badge/License-AGPL--3.0-blue)](LICENSE)

NekoMusic 第三方下载插件。站内曲库没有匹配结果时，由插件接管网易云音乐、QQ 音乐取链与下载，并完成歌词处理、内容过滤和入库。

> 关键词：NekoMusic 插件、Fetch Plugin、第三方下载、网易云音乐下载、QQ 音乐下载、歌单导入、歌单补全、音乐插件、Java 插件、Maven、歌词清理。

## 功能

- 站内未命中时自动获取第三方曲目。
- 支持网易云音乐与 QQ 音乐下载源。
- 支持扫码登录与登录凭据保存。
- 支持优先音质、HTTP 超时和并发数配置。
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

- 网易云音乐：启用状态、扫码登录、优先音质、超时、并发数。
- QQ 音乐：启用状态、扫码登录。
- 内容过滤：每行一个关键词，命中后不会从第三方来源下载入库。

## 目录结构

```text
src/main/java/com/claude/fetch/          插件生命周期、接口和下载流程
src/main/java/com/claude/fetch/client/   网易云 / QQ 音乐客户端
src/main/java/com/claude/fetch/util/     歌词解析、清理、网络工具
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
qq_search_fill.enabled
qq_search_fill.cookie
content_filter.blacklist
```

## 安全说明

- 插件运行在受信任 Java 插件环境中，只安装来源可信的 JAR。
- 登录凭据仅保存在插件设置表中。
- 插件设置接口需要管理员身份。
- 下载前会执行存储容量检查和内容过滤。

## License

AGPL-3.0. See [LICENSE](LICENSE).
