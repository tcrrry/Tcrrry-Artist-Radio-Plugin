# Tcrrry 歌手电台 1.0.1

适配 AM++ 1.7.5／Apple Music 7.1.0（1635），支持 Android 12（API 31）及以上。

- **冷启动免预播直启电台**：启动时自动查找已运行的 `MediaPlaybackService`（通过 `ActivityThread.mServices`），并在服务尚未创建时通过标准 `MediaBrowser` 自动唤醒并短暂轮询等待控制器就绪。打开 Apple Music 后无需先手动播放任意歌曲，直接点电台卡片即可立即开播。
- **空队列智能回退**：当前队列为空时点击「下一首开始」或「添加到队尾」，自动转为直接起播而不再报错提示。
- **冷启动空队列安全加固**：加固 `snapshot` 与连续播放状态读取的空值保护，并监听 `MediaPlaybackService.onDestroy` 与插件卸载时的 `MediaBrowser.disconnect()`，避免旧引用或连接泄漏。

在 AM++ 插件管理器覆盖导入 **Tcrrry-Artist-Radio-Plugin-1.0.1.zip**，保留原有电台、权重与屏蔽配置。完整校验值见附件 `SHA256SUMS.txt`。
