# 分屏内存压力验收

用两个独立的测试连接打开本地工作区，各输入一段未提交的草稿。将第二个工作区置于主窗，模拟内存警告，再交换主副窗。检查草稿、焦点、主窗交互和服务端首页请求次数，记录系统及 WebView 版本。

## Android

运行 `WorkspaceSplitInstrumentedTest.memoryWarningPausesOnlySecondaryAndPromotionResumesSameWebView`。测试在调试包内向管理器投递低内存通知，验证副窗调用了 `WebView.onPause()` 并出现暂停角标，主窗能继续交互。提升副窗后应在同一个 WebView 上调用 `onResume()`，页面没有重新加载。手工复核时，可在副窗带动画或计时器的页面上观察效果。不同 WebView 实现仍可能执行脚本或更新画面，验收不要求冻结最后一帧，也不允许调用会影响主窗的全局 `pauseTimers()`。

## iOS

在模拟器或测试设备触发内存警告，等副窗预览出现后交换窗口，核对主窗恢复交互。另一次在快照完成前移除副窗、为同一连接重新绑定并加入阵列，确认旧画面不会出现在新会话中。用 `WorkspaceManagerTests` 中的延迟回调测试复核移除、重绑、提升后再次降级及清空阵列的顺序。
