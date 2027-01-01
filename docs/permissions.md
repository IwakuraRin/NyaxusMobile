# 手机端权限清单

## 1. 运行时动态权限（逐一弹窗申请）
| 权限项 | Android 权限常量 | 业务用途 |
| :--- | :--- | :--- |
| **相机** | `CAMERA` | 对话附件「相机」拍照上传（`FileProvider` + `ACTION_IMAGE_CAPTURE`）、WebView 视频采集 |
| **相册与照片** | Android 14+ `READ_MEDIA_IMAGES` / `READ_MEDIA_VISUAL_USER_SELECTED`；Android 13 `READ_MEDIA_IMAGES`；Android 12- `READ_EXTERNAL_STORAGE` | 对话附件「照片」批量上传、个人资料头像选择 |
| **麦克风** | `RECORD_AUDIO` | 语音输入、云电脑远程音频采集（授权后再放行 `WebChromeClient.onPermissionRequest`） |
| **通知推送** | Android 13+ `POST_NOTIFICATIONS` | 接管、目标进度与任务完成提醒 |
| **文件存储与下载** | Android 13+ 自动托管，Android 10–12 `READ_EXTERNAL_STORAGE`，更早版本另申请 `WRITE_EXTERNAL_STORAGE` | 对话附件「文件」上传、通过系统文档选择器保存下载文件 |

通讯录、日历和短信通过本机连接器单独申请 `READ_CONTACTS`、`READ_CALENDAR` 和 `READ_SMS`，不计入权限面板的 9 项状态。

## 2. 系统设置特殊权限（一键直达对应系统页）
| 权限项 | 系统入口 | 业务用途 |
| :--- | :--- | :--- |
| **忽略电池优化** | `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | 防止息屏/切后台时 SSE 长连接与云电脑连接被系统回收 |

## 3. 普通权限（安装即自动授予）
- `INTERNET` / `ACCESS_NETWORK_STATE`：云端连接与网络状态检测
- `VIBRATE`：对话气泡长按与右滑引用触感反馈
- `MODIFY_AUDIO_SETTINGS`：语音与远程音频路由控制

## AndroidBridge 权限接口
- `AndroidBridge.getPermissionsStatus()`：返回 9 项权限实时状态 JSON
- `AndroidBridge.requestPermission(key)`：单独申请指定权限（`camera` / `photos` / `microphone` / `notifications` / `storage` / `battery_optimization`）
- `AndroidBridge.requestAllPermissions()`：按顺序申请面板内尚可申请的相机、照片、麦克风、通知与存储权限
- `AndroidBridge.openAppSettings()`：跳转本应用系统权限设置页
- 回调：`window.__coneOnPermissionsUpdated(snapshot, changedKey)`（每次授权结果返回及 `onResume` 自动刷新）
