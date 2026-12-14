> [!IMPORTANT]
> **项目迁移通知**：本项目已整合迁移至一体化模块 **[MAGA（DeaAnchora/MAGA）](https://github.com/DeaAnchora/MAGA)**，后续功能更新与问题修复均在新仓库持续维护，本仓库不再单独发版。
>
> - **MAGA 最新版下载**：[MAGA Releases](https://github.com/DeaAnchora/MAGA/releases/latest)（`v1.1.0` 完整保留小白条优化全部功能，并整合桌面分页模糊、平板桌面增强与通知优先级修复）。
> - **配置平滑迁移**：安装 MAGA 前请先导出本模块配置备份，并在 LSPosed 中停用或卸载本模块；安装 MAGA 后可在「工具」页直接导入旧版 `HyperBarOpt` 备份文件。

# 小白条优化 · HyperBarOpt

面向小米 **HyperOS 4（Android 17 / API 37）** 全面屏手势导航的 LSPosed 模块（最低兼容 Android 12 / API 31，旧版本使用兼容 Hook）。
支持针对每个应用独立配置手势小白条表现，也提供按需运行的「一键自动扫描适配」流程；**日常生效无需 App 常驻后台或常开无障碍服务**。

## 核心特性

- **三种显示策略，按应用精细控制**
  - **隐藏小白条**：将导航栏 Insets 归零并隐藏小白条与底栏背景，适合旧版带底部 Tab 栏、小白条遮挡或留白突兀的应用；完整保留全面屏返回/切应用手势及输入法顶起。
  - **隐藏白条背景**：去除导航栏底色与底部占位，保留悬浮小白条覆盖在页面内容之上，适合未做沉浸适配且底部无 Tab 栏的工具类应用。
  - **保持正常**：完全维持系统原生表现，适合已做好 Edge-to-Edge 沉浸适配的应用及游戏。
- **零后台常驻**：日常逻辑由 LSPosed 注入至系统框架（`android`）与系统界面（`com.android.systemui`），直接读取持久化配置，划掉应用进程后仍正常生效。
- **按需一键自动扫描适配（需 Root）**
  - 扫描前自动暂停模块优化，在原生状态下逐个冷启动用户应用并等待页面稳定后识别底栏与沉浸特征。
  - 仅在扫描期间临时启用无障碍服务，结束、取消或异常中断时自动关闭无障碍并恢复原开关状态。
  - 自动跳过横屏游戏/应用；遇到隐私协议、登录页、权限弹窗等首次门禁时保守记录为「保持系统默认」，支持后续单独重试。
  - 每扫描完一个应用立即清理其后台，避免连续启动造成卡顿，同时保护扫描前原本正在运行的最近任务与活跃前台服务。
- **安全与隐私**：门禁与底栏特征仅在内存中实时判定，不记录、不保存、不上传任何界面文本；所有界面边界避开锁屏、桌面、通知栏、控制中心及输入法窗口。
- **便捷交互**：Material 3 界面，跟随系统深浅色；支持搜索、按模式筛选，并提供控制中心「小白条模式」快捷磁贴，修改策略即时生效、无需重启。

## 模式说明

| 模式 | 实际行为 |
| --- | --- |
| 自动识别 | 尊重应用主动隐藏导航栏或已实现的沉浸效果。扫描识别到原生底部 Tab 栏（`targetSdk ≤ 34`）时隐藏小白条；未识别到 Tab 栏且未沉浸时隐藏白条背景；未扫描、未能进入主页或横屏应用默认保持系统正常。 |
| 隐藏小白条 | 导航栏 Insets 归零，隐藏小白条与底栏背景，不改变手势区域与 IME 布局。 |
| 隐藏白条背景 | 导航栏 Insets 归零，透明化底栏背景，保留悬浮小白条。 |
| 保持正常 | 不介入，保持系统默认。 |

## 使用方法

1. 从 [Releases](https://github.com/DeaAnchora/HyperBarOpt/releases) 下载并安装最新 APK。
2. 在 LSPosed 中启用 **小白条优化**，勾选作用域：
   - **系统框架（`android`）**
   - **系统界面（`com.android.systemui`）**
   - （可选）模块自身，用于在首页展示自检状态。
3. **重启一次手机** 使模块生效。
4. 打开 App，点击「一键 Root 授权」（或通过 ADB 执行 `adb shell pm grant io.hyperbar.opt android.permission.WRITE_SECURE_SETTINGS`）。
5. 按需点击「一键自动扫描适配」批量识别已安装应用，或在列表中直接为单个应用指定策略；也可以在系统控制中心添加「小白条模式」快捷磁贴随时切换。

## 兼容性与说明

- 已在 **Xiaomi 17 Pro Max / HyperOS 4（OS4.0.8.0.XPBCNXM，Android 17 / API 37）** 上核对核心系统签名并实机验证。
- 涉及私有系统接口（`InsetsPolicy`、`DisplayPolicy`、`HomeHandleVisibilityController`、`BarTransitions`），不同版本 ROM 如遇签名差异会自动回退或保持原生行为，避免系统界面异常。
- 自绘界面（如 Flutter / 游戏引擎等不暴露标准无障碍节点的页面）建议手动设置模式。

## 从源码构建

环境要求：JDK 17、Android SDK（`compileSdk 35` / `minSdk 31`）。

```bash
./gradlew clean :app:assembleDebug :app:testDebugUnitTest
```

生成的安装包位于 `app/build/outputs/apk/debug/app-debug.apk`。

## License

[MIT](LICENSE)
