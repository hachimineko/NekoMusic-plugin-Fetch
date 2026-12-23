# 第三方说明

## Apple Music 播放链路

本项目的 Apple Music 播放解析、Widevine 许可证交换格式和随包 Widevine L3 设备资源参考了以下 AGPL-3.0 开源实现：

- [LYJW131/mygo-music-apple-music](https://github.com/LYJW131/mygo-music-apple-music)（commit `b5e4f25f21fba4ff1c93ec9c5df0e2f8d5d3f7ac`）
- [Seeridia/ypm-plugin-apple-music](https://github.com/Seeridia/ypm-plugin-apple-music)

这些实现与本项目一样采用 AGPL-3.0，相关代码已按本项目结构重写为 Java。

## Apple ID 原生登录

`apple-helper/` 及随包 `amlogin-linux-amd64` 使用
[SyngUp/amcore-hiro-go](https://github.com/SyngUp/amcore-hiro-go) v1.7.1（AGPL-3.0）
完成 Apple ID 认证、设备注册与 `media-user-token` 签发。

## FFmpeg

Apple Music CENC fMP4 解密依赖运行环境中的 `FFmpeg` 可执行文件；本项目不随 JAR 分发 FFmpeg 二进制。
FFmpeg 的许可与分发要求以其上游项目及运行环境所安装的构建为准。
