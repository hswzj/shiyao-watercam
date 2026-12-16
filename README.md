# 世耀工程相机（Watermark Camera）

一款轻量的 Android 水印相机：按下快门即在照片上烧录**天气、经纬度、地址、工程名称与时间**水印，用于施工记录、工程打卡、现场取证。

- 包名：`com.xiaohuang.watercam`
- 版本：11.0（versionCode 74）
- 最低支持：Android 7.0（API 24），targetSdk 33

## 功能

- **双水印样式**：施工记录样式（信息带）、打卡样式（角标），白/黑两套配色，可切换横竖构图。
- **地址格式化**：按 `市 + 县(区) + 路 + 门牌号 + 公司名 + 附近` 输出，例如 `衡水市冀州区纬二路6号世耀工程附近`；同一时刻只保留**最近的一个地点**，不会把两个 POI 连成一句。
- **定位**：系统 `LocationManager` 取经纬度；逆地理优先用系统 `Geocoder`，字段不足时回退到 BigDataCloud，全部失败才显示“正在定位”。
- **天气**：Open-Meteo 为主，wttr.in 备用，取温度与天气现象。
- **拍摄**：前后摄切换、闪光灯、双指捏合变焦（1x～相机上限，双击复位 1x，成片跟随缩放）。
- **拍完就地确认**：不弹窗、不转场，画面尺寸与位置保持不变；快门原位变「确认」，左边「重拍」、右边「分享」，返回键等同重拍。
- **控制区**：每个按钮都带中文标签（闪光灯 / 设置 / 切换 / 分享），图标只做辅助；闪光灯开启时按钮整体变琥珀色，快门按下有内缩反馈。
- **可调项**：水印位置（九宫格）、字号、透明度、纸张比例、工程名文字。

## 目录结构

```
AndroidManifest.xml           清单（权限、启动 Activity）
java/com/xiaohuang/watercam/
  MainActivity.java           相机控制、拍照保存、UI 交互（约 1600 行）
  LocationHelper.java         定位、逆地理、地址归一化（poi/orgName/firstPlaceName）
  WatermarkRenderer.java      水印绘制（composeAddress 统一地址排版）
  Prefs.java                  参数持久化
  IconBtn.java                带文字说明的控制按钮（图标 + 标签 + 状态底色）
res/
  drawable/                   按钮、卡片、图标等矢量 XML
  layout/ layout-land/        主界面、设置弹窗、确认页
  mipmap-*/ic_launcher.png    启动图标（5 档密度）
  values/                     字符串与主题
build.sh                      原构建脚本（build-tools 34 / android-34）
build_local.sh                本机可用构建脚本（build-tools 33 / android-33）
.github/workflows/            GitHub Actions 构建流水线
```

## 构建

工程不使用 Gradle，直接用 SDK 命令行工具链打包：`aapt2 → javac → d8 → zipalign → apksigner`。

依赖：

- JDK 11
- Android SDK：`build-tools/33.0.2`、`platforms/android-33/android.jar`

```bash
# 按本机 SDK / JDK 路径调整 build_local.sh 顶部的 JAVA_HOME、SDK、BT
./build_local.sh                        # 输出 世耀工程相机-v10.7.apk
./build_local.sh 我的签名包.apk          # 或指定输出文件名
```

签名：脚本读取根目录的 `wmkey.jks`（alias `wmcam`）。**签名密钥不入库**；自行构建请生成自己的 keystore，并通过环境变量指定：`KS_PATH`、`KS_PASS`、`KEY_PASS`、`KEY_ALIAS`。密钥缺失时脚本仍会完成打包，但产物未签名、不能安装。

## 持续集成

`.github/workflows/build-apk.yml`：推送 `v*` 标签或手动触发（Actions → Build APK → Run workflow）时，在 `ubuntu-latest` 上安装 JDK 11、build-tools 33.0.2、android-33，执行 `build_local.sh` 出包；产物上传到 Actions Artifacts，打标签时再自动创建 Release 并附上 APK。

签名需要仓库 Secrets（Settings → Secrets and variables → Actions）：

| Secret | 内容 |
| --- | --- |
| `KEYSTORE_BASE64` | `base64 -w0 wmkey.jks` 的输出 |
| `KS_PASS` | keystore 口令 |
| `KEY_PASS` | key 口令（与上面相同可省略，脚本会回退到 `KS_PASS`） |

没配密钥流水线也能跑通，只是产出未签名 APK，不能直接安装。标签名建议与 `build_local.sh`、`AndroidManifest.xml` 里的 versionName 对齐。

## 使用

1. 授予相机与定位权限（仅使用期间允许定位）。
2. 设置中填写工程名称，选择水印样式、位置与配色。
3. 回到取景界面，等地址行不再显示“正在定位”后按下快门。
4. 确认页点 √ 保存，成片写入 `Pictures/水印相机/WM_yyyyMMdd_HHmmss.jpg`。

## 已知限制

- 地址精确到路名/门牌号取决于系统逆地理返回的字段。部分机型在同一坐标只返回“省+市+区+镇+兴趣点”，此时会退化为 `市 + 区 + 兴趣点 + 附近`，这是数据源限制，非应用 bug。
- 省电模式下后台定位可能被系统限制，建议现场保持应用在前台。

## 许可

仅供学习与自用。第三方图标与素材版权归原作者所有。
