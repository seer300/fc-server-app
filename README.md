# 看房管家 · Android

现场用手机离线录入，回家在 fc-server 的 Web 端整理、对比和统计。

## 构建与安装

- 环境：JDK 17、Android SDK Platform 35、Android SDK Build-Tools、Gradle Wrapper 8.11.1。
- 用 Android Studio 打开本目录，或设置 `ANDROID_HOME` 后在 PowerShell 执行：

  ```powershell
  .\gradlew.bat :app:assembleDebug
  ```

- 调试 APK 在 `app/build/outputs/apk/debug/app-debug.apk`，可用 Android Studio 或 `adb install -r` 安装。最低 Android 8.0（API 26）。发布构建需使用自己的密钥签名，升级安装时请保持签名一致。

## 连接 Web

1. App 固定连接 `http://47.108.252.203:5173`。Android 的 HTTP 放行范围限定为这个 IP。首次联网同步会下载小区、房源、字段模板和检查表。
2. 运行旧版后端时，App 可通过原有 Web 接口读取数据，待上传的草稿和照片仍保存于本机。部署包含 `/api/mobile` 的后端并重启后，点「同步」里的「立即同步」即可发送排队的内容。若使用 Nginx 且上传照片返回 HTTP 413，可将代理的请求体上限设为 `21m`。
3. 可离线新增或编辑小区和房源。照片使用系统相机拍摄或从系统照片选择器导入。「保存并同步」会先提交到本机队列，恢复网络后按小区、房源、照片的顺序上传。缓存未变更时只校验版本，继续使用本机数据。
4. 如果同一条记录在 Web 先有改动，App 会保留本机修改并在同步页显示冲突。从「查看冲突」打开记录后可载入服务器最新数据。你修改过的字段和新拍照片会保留在草稿中，核对后再提交。

首页、小区列表、详情和对比采用与移动 Web 一致的入口和布局。已有档案的评分、看房问答和模板维护在 App 内打开同站点的在线页面。同步页展示草稿、待传记录、照片、错误信息和最近同步时间。待同步照片保留在 App 私有目录，卸载或清除应用数据会删除尚未同步的本地内容。

小区详情的「评分」上方和房源详情的「看房问答」上方可以直接「拍照」或「上传图片」。照片会关联到当前记录，先保存到手机。已经提交的记录会自动排队上传，草稿的照片会随草稿一起提交。

## 真机验收

1. 有网络时首次同步，确认曾在 Web 创建的小区可选。
2. 开飞行模式，填写房源标题、报价和检查表。分别用系统相机拍照和用系统照片选择器导入照片。整个过程无需授予 App 相机或相册访问权限。
3. 切到相机或其他 App，让看房记录退到后台。用 ADB 执行 `adb shell am kill com.fcserver.house`（或由系统回收进程），重新打开后确认可继续填写，照片可查看。
4. 保持离线，提交小区和所属房源。恢复网络后确认 Web 展示同一条房源、问题答案和照片。上传期间断线后重新联网，确认重试没有创建重复记录。
5. 用发布构建测冷启动、照片列表滚动和连续拍照，并用 Android Studio 的 APK Analyzer 核对包体和最终权限清单。

## 工程

Compose Material 3 界面，Android SQLite 持久化，WorkManager 排队同步。系统相机的临时 URI 通过 FileProvider 提供，系统照片选择器只返回选择的文件。APK、Gradle 缓存、本机 SDK 路径及签名文件由 Git 忽略，Gradle Wrapper 随代码提交。

服务端同步回归测试位于 fc-server 的 `backend/tests/test_mobile_sync.py`。在后端 Python 环境安装 `mongomock` 和 `httpx<0.29`，在 `backend` 执行 `python -m unittest discover -s tests -v`。
