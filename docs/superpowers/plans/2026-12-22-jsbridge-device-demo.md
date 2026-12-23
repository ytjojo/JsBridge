# JSBridge Device Demo Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 将 `example` 扩展成覆盖双向桥接、异常、生命周期、来源限制和压力场景的真机人工回归 Demo。

**Architecture:** 保留单 Activity。Native 控制区调用 `BridgeWebView` 并记录 Native 日志，`demo.html` 提供 JS 场景和页面日志；第二个本地页面用于验证导航与页面代次。

**Tech Stack:** Java 17、Android XML、HTML、原生 JavaScript、现有 Gson 与 JsBridge API。

**Spec:** `docs/superpowers/specs/2026-12-22-jsbridge-device-demo-design.md`

## Global Constraints

- 保留 `MainActivity`、`demo.html` 和文件选择的现有能力。
- 保留仓库已有未提交修改，不清理、不回退、不覆盖无关内容。
- 使用现有 Java、XML、HTML 和 JavaScript，不增加依赖。
- 不修改 Android 主工程，不执行编译。
- 网络安全测试使用用户输入的 HTTP(S) URL，不依赖固定外部测试服务。
- 不创建 Git 提交，除非用户另行要求。

## Review Focus

- JS 对象经协议传输后可能是 JSON 字符串：日志必须同时显示原始值和类型，避免误判。
- 延迟响应遇到页面导航：回调只能完成一次，旧页面结果不能污染新页面。
- 来源白名单按 scheme、host、port 精确匹配：测试入口需分别展示允许与拒绝结果。
- Activity 销毁和文件选择取消：回调必须清空，WebView 必须释放，不能继续写 UI。
- 并发与启动队列：每个请求使用独立 ID，日志能识别串回调、漏回调和重复回调。

---

### Task 1: Native 场景控制区与桥接 Handler

**Files:**
- Modify: `example/src/main/java/com/ytjojo/jsbridge/example/MainActivity.java`
- Modify: `example/src/main/res/layout/activity_main.xml`
- Modify: `example/src/main/res/values/strings.xml`

**Interfaces:**
- Consumes: `BridgeWebView.callHandler`、`registerHandler`、`unregisterHandler`、`setDefaultHandler`、`addAllowedBridgeOrigin`、`OnBridgeCallback.onError`。
- Produces: H5 可调用 Handler：`native.echo`、`native.default`、`native.sync`、`native.async`、`native.background`、`native.noCallback`、`native.throw`、`native.error`、`native.timeout`、`native.duplicate`、`native.large`、`native.registerProbe`。

- [ ] **Step 1: 扩展 XML 控制区**
保留 `webView`，增加 origin 输入框、Native→JS 基础/异常/异步/并发按钮、刷新与第二页按钮、允许/拒绝来源加载按钮和 Native 日志 `TextView`。WebView 使用剩余高度，控制区可滚动。

- [ ] **Step 2: 实现统一 Native 日志与回调**
增加 `log(String scenario, String result)` 和 `callback(String scenario)`；成功日志包含数据，失败日志包含 `BridgeError.code`、`handlerName`、`message`，主线程更新 UI 并输出 Logcat。

- [ ] **Step 3: 注册 JS→Native Handler**
实现 Interfaces 中的 Handler；异步响应使用不同延迟，子线程响应回到主线程，重复响应连续调用两次，大数据返回带长度和校验信息。将现有 `submitFromWeb`、默认 `send` 和文件选择能力保留。

- [ ] **Step 4: 实现 Native→JS 操作**
调用 JS Handler `js.echo`、`js.async`、`js.throw`、`js.timeout`、`js.duplicate`、`js.missing`、`js.large`；覆盖空参数、复杂 JSON、子线程调用、默认消息和 50 个独立 ID 的并发调用。回调不设置时间超时，不回调场景用于验证持续等待及页面清理。

- [ ] **Step 5: 完成导航、来源与生命周期操作**
实现刷新、加载第二页、允许后加载和直接加载 URL；自定义 Client 继续转发文件选择、标题、进度与加载错误。`onPause/onResume` 调用 `BridgeCore`，`onDestroy` 取消文件回调并保留现有 `BridgeCore.onDestroy(webView)`。

- [ ] **Step 6: 静态检查 Task 1**
检查所有 XML ID 均有对应绑定、所有 JS Handler 名称与 Task 2 一致、所有按钮均有监听器；不运行 Gradle。

### Task 2: H5 场景、日志与第二页面

**Files:**
- Modify: `example/src/main/assets/demo.html`
- Create: `example/src/main/assets/bridge_second.html`

**Interfaces:**
- Consumes: Task 1 的 Native Handler 和 Native→JS 操作。
- Produces: JS Handler `js.echo`、`js.async`、`js.throw`、`js.timeout`、`js.duplicate`、`js.large`；默认 Handler；H5 场景按钮及带时间的结果日志。

- [ ] **Step 1: 建立 H5 测试骨架**
按基础调用、数据协议、异常超时、生命周期、安全、并发分组；增加 `run(name, action)`、追加日志、错误格式化和值类型展示，使用 `textContent` 防止测试 HTML 字符串被当作标记执行。

- [ ] **Step 2: 实现桥接初始化和 JS Handler**
保留 `WebViewJavascriptBridgeReady` 兼容逻辑与默认 `init`；注册 Task 1 所需 Handler，覆盖同步、异步、异常、超时、重复回调和大数据响应。

- [ ] **Step 3: 实现 JS→Native 场景**
覆盖命名/default、无回调、同步/异步/子线程、异常/主动错误/超时/重复响应、注销后缺失 Handler、null/字符串/数字/布尔/数组/对象/Unicode/特殊字符/大数据。每项显示实际错误码或返回内容。

- [ ] **Step 4: 实现 Token、生命周期与压力入口**
直接调用 `AndroidBridge.callFromWeb` 构造空 Token、错误 Token 和旧 Token 请求，预期 Native 拒绝且 H5 记录已触发；提供刷新、跳转第二页、导航前发起延迟请求及 50/100 次并发按钮。第二页重新等待 Ready、注册 `js.echo` 并提供返回按钮。

- [ ] **Step 5: 保留并验证文件选择入口**
保留文件输入框，增加取消说明和选择结果日志；不引入新的 Web 库。

- [ ] **Step 6: 静态检查 Task 2**
使用 `node --check` 检查提取后的 JavaScript 语法；用脚本核对 Task 1/2 的 Handler 名称集合及 HTML 中按钮绑定，不加载网络页面。

### Task 3: 场景覆盖与交付核对

**Files:**
- Review: `example/src/main/java/com/ytjojo/jsbridge/example/MainActivity.java`
- Review: `example/src/main/assets/demo.html`
- Review: `example/src/main/assets/bridge_second.html`
- Review: `example/src/main/res/layout/activity_main.xml`

**Interfaces:**
- Consumes: Task 1 和 Task 2 的完整 Demo。
- Produces: 可安装后人工执行的场景清单及未执行真机验收的明确说明。

- [ ] **Step 1: 对照设计逐项核对**
逐项映射初始化、双向调用、数据、异常、生命周期、来源、安全、并发和 WebView 协同场景；缺少入口或预期说明的项目补齐。

- [ ] **Step 2: 检查资源与 JavaScript**
解析 XML，检查字符串资源、ID、JavaScript 语法和重复 ID；检查 Java 括号、导入和生命周期路径的静态一致性，不执行编译。

- [ ] **Step 3: 检查最终差异**
运行 `git diff --check` 和 `git status --short`，确认只新增设计/计划及 Demo 文件改动，既有库代码修改保持不变；汇总真机执行方法和未验证项。
