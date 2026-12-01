# Smart Wardrobe 只读代码审计报告

**审计范围：**2026 年 11 月 28 日当前工作目录中的源码、配置和本地资源。本报告依据静态代码检查；审计时未修改已有文件，未执行构建、自动化测试或手机实测。因此，“已实现”表示可从代码追踪到界面入口、处理逻辑和结果去向，不代表本次验证了运行效果或模型准确率。当前工作树原有修改和删除项，其中 `e2e_tests/` 文件已从工作树删除；以下以当前实际存在的文件为准。

## 1. 项目概览与真实技术栈

**项目类型。**这是单模块原生 Android App，应用源码是 Java 17；代码中未发现 Kotlin、React、Web 前端或独立后端工程。[`settings.gradle`](settings.gradle) 只包含 `:app`，[`app/build.gradle`](app/build.gradle) 配置 `com.android.application`、Java 17、`compileSdk 36`、`minSdk 28`、`targetSdk 35`、版本 `0.6.15`。入口是 [`AndroidManifest.xml`](app/src/main/AndroidManifest.xml) 注册的 `MainActivity.onCreate()`，实现见 [`MainActivity.java`](app/src/main/java/com/smartwardrobe/local/MainActivity.java)。

| 技术或依赖 | 配置版本及代码用途 |
|---|---|
| Android Gradle Plugin、Gradle | AGP `9.2.1`；Wrapper `9.4.1`。见 [`app/build.gradle`](app/build.gradle)、[`gradle-wrapper.properties`](gradle/wrapper/gradle-wrapper.properties)。 |
| Android UI、状态 | 系统 `View`、`Activity`、`SharedPreferences`、`Bundle`；`MainActivity.page()` 在 Java 中创建页面并自行维护导航状态。主题是系统 `Theme.Material.Light.NoActionBar`。见 [`MainActivity.java`](app/src/main/java/com/smartwardrobe/local/MainActivity.java)、[`styles.xml`](app/src/main/res/values/styles.xml)。 |
| AndroidX | `fragment:1.8.6`、`core:1.13.1`；用于 `CareScanActivity` 的 `FragmentActivity`、`FileProvider` 等。见 [`app/build.gradle`](app/build.gradle)、[`CareScanActivity.java`](app/src/main/java/com/smartwardrobe/local/CareScanActivity.java)。 |
| CameraX | `camera-camera2`、`camera-lifecycle`、`camera-view` 均为 `1.4.2`；`CareScanActivity.startCamera()` 用于洗标实时预览和帧分析。见 [`app/build.gradle`](app/build.gradle)、[`CareScanActivity.java`](app/src/main/java/com/smartwardrobe/local/CareScanActivity.java)。 |
| 图像识别 | `onnxruntime-android:1.23.2`，由 `ImageAnalysis.YoloGarment.detect()` 和 `YoloCareSymbols.detect()` 在设备上运行 ONNX 模型；`text-recognition-chinese:16.0.1`，由 `ImageAnalysis.BundledText.read()` 做文字识别。见 [`app/build.gradle`](app/build.gradle)、[`ImageAnalysis.java`](app/src/main/java/com/smartwardrobe/local/ImageAnalysis.java)、[`YoloCareSymbols.java`](app/src/main/java/com/smartwardrobe/local/YoloCareSymbols.java)。 |
| 数据与网络 | `WardrobeStore` 直接继承 Android `SQLiteOpenHelper`；`SeasonWeather.fetch()` 使用 Java `HttpURLConnection`，`TaobaoImport.download()` 使用 `HttpsURLConnection`。配置中没有 Room、Retrofit 或 OkHttp 依赖。见 [`WardrobeStore.java`](app/src/main/java/com/smartwardrobe/local/WardrobeStore.java)、[`SeasonWeather.java`](app/src/main/java/com/smartwardrobe/local/SeasonWeather.java)、[`TaobaoImport.java`](app/src/main/java/com/smartwardrobe/local/TaobaoImport.java)。 |

**运行方式。**[`README.md`](README.md) 给出 `gradlew.bat assembleDebug`，并要求打包前具备两个 ONNX 模型。审计时本机 `app/src/main/assets/` 存在 `garment.onnx`、`care-yolo11m.onnx`，但 [`.gitignore`](.gitignore) 排除了 `*.onnx`，所以仅凭 Git 中的源码不能保证另一台机器直接完成含模型构建。**独立后端服务：代码中未实现**；衣物数据主要保存在本机，但 `SeasonWeather.fetch()` 和 `TaobaoImport.browse()/download()` 会访问网络，不能称整个 App 完全离线。见 [`WardrobeStore.java`](app/src/main/java/com/smartwardrobe/local/WardrobeStore.java)、[`SeasonWeather.java`](app/src/main/java/com/smartwardrobe/local/SeasonWeather.java)、[`TaobaoImport.java`](app/src/main/java/com/smartwardrobe/local/TaobaoImport.java)。

## 2. 目录结构与整体架构

```text
smart-wardrobe/
├─ app/
│  ├─ build.gradle                 Android 应用配置
│  └─ src/main/
│     ├─ AndroidManifest.xml       权限、Activity、FileProvider
│     ├─ java/com/smartwardrobe/local/
│     │  ├─ MainActivity.java      主入口、页面容器、导航、照片选择
│     │  ├─ ClosetScreens.java     衣橱、档案、洗护、换季
│     │  ├─ OutfitScreens.java     色盘、穿搭画布、穿着日历
│     │  ├─ WardrobeStore.java     SQLite 与照片文件读写
│     │  ├─ ImageAnalysis.java     衣物检测、OCR、颜色匹配规则
│     │  ├─ GarmentColors.java     主色提取
│     │  ├─ CareScanActivity.java  洗标相机
│     │  └─ MotionOutfitActivity.java 等 UI／交互辅助类
│     ├─ assets/                   ONNX 模型、类别及翻译 TSV
│     └─ res/                      文字、主题、图标、FileProvider XML
├─ model/                          Python 训练、生成数据、检查脚本及 SVG 模板
├─ literature/                     本地文献 PDF；不参与 App 运行
└─ gradle/、settings.gradle        Gradle Wrapper 与单模块声明
```

职责可由 [`MainActivity.java`](app/src/main/java/com/smartwardrobe/local/MainActivity.java) 的 `onCreate()/page()`、[`WardrobeStore.java`](app/src/main/java/com/smartwardrobe/local/WardrobeStore.java) 的构造器和 `onCreate()`、[`model/train.py`](model/train.py) 的训练入口及 [`settings.gradle`](settings.gradle) 核对。`model/` 的 Python 是开发阶段工具，**手机运行时不执行这些 Python 脚本**。

**实际架构。**代码采用“Activity + 页面辅助类 + 本地存储类”的单模块组织方式：`MainActivity` 持有 `ClosetScreens`、`OutfitScreens` 和 `WardrobeStore`，页面类直接调用存储类；`MainActivity.page()` 手工管理页面与返回路径。**MVVM、Clean Architecture、独立 Repository／DAO 接口层：代码中未实现**；不能仅凭有 UI 类和数据库类认定 MVVM。见 [`MainActivity.java`](app/src/main/java/com/smartwardrobe/local/MainActivity.java)、[`ClosetScreens.java`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)、[`WardrobeStore.java`](app/src/main/java/com/smartwardrobe/local/WardrobeStore.java)。

**实际数据流：**`ClosetScreens.showAddOptions()` → `MainActivity.requestImage()/onActivityResult()` → `ClosetScreens.Editor.useImage()/identify()` → `ImageAnalysis.YoloGarment.detect()` 与 `GarmentColors.read()` → 编辑页供用户核对 → `ClosetScreens.Editor.save()` → `WardrobeStore.save()` 写 SQLite 和私有照片文件。见 [`ClosetScreens.java`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)、[`MainActivity.java`](app/src/main/java/com/smartwardrobe/local/MainActivity.java)、[`ImageAnalysis.java`](app/src/main/java/com/smartwardrobe/local/ImageAnalysis.java)、[`GarmentColors.java`](app/src/main/java/com/smartwardrobe/local/GarmentColors.java)。

## 3. 数据模型与持久化机制

以下字段、类型及外键来自 [`WardrobeStore.onCreate()/createDraftTable()`](app/src/main/java/com/smartwardrobe/local/WardrobeStore.java)；`INTEGER` 中的状态值在 Java 的 `Garment` 中表示为 `boolean`。

| 实体／表 | 字段及 SQLite 类型 | 业务含义与关联 |
|---|---|---|
| `garment` | `id INTEGER`；`name,type TEXT NOT NULL`；`brand,fabric,original,photo,processed,care,symbols,source_text,label_text,created TEXT`；`seasons,favorite,dirty,stored,archived,wash_every,idle_days,cutout_left,cutout_top INTEGER` | 衣物主档案。照片字段保存文件名；季节为位掩码；其他表以 `garment.id` 关联。见 `Garment`、`save(Garment,…)`。 |
| `color` | `garment,position,rgb,percent,is_primary INTEGER`；`name TEXT` | 一件衣物按 `position` 排列的颜色；复合主键 `(garment,position)`，删除衣物级联删除。见 `Swatch`、`save(Garment,…)`。 |
| `wash` | `id,garment INTEGER`；`day TEXT` | 每次洗涤记录；`garment` 外键级联删除。见 `wash()`、`washes()`。 |
| `care_event` | `id,garment,wash_checkpoint INTEGER`；`day,note TEXT` | 护理检查及当时累计洗涤次数，用于计算距上次检查又洗了几次。见 `insertCheck()`、`usage()`。 |
| `outfit` | `id INTEGER`；`name TEXT NOT NULL`；`scene TEXT` | 已保存穿搭的名称、场景。见 `save(Outfit)`。 |
| `outfit_layer` | `outfit,position,garment INTEGER`；`x,y,scale,rotation REAL` | 穿搭中的衣物及画布位置、缩放、旋转；关联 `outfit` 和 `garment`。见 `save(Outfit)`。 |
| `outfit_draft` | `id,outfit,mark_dirty INTEGER`；`day,name,scene,layers TEXT` | 未完成穿搭草稿；`layers` 是 JSON 字符串，不是逐层外键记录。见 `saveDraft()/outfitDrafts()`。 |
| `history` | `id,outfit INTEGER`；`name,scene,day TEXT` | 某日穿着事件；关联已保存穿搭时有 `(outfit,day)` 唯一约束，删除穿搭时 `outfit` 置空。见 `wear()/history()`。 |
| `history_garment` | `history,garment INTEGER` | 穿着事件与实际单品的关联，复合主键 `(history,garment)`。见 `wear()/wornGarments()`。 |
| `file_cleanup` | `name TEXT PRIMARY KEY` | 删除衣物后待清理的照片队列；SQLite 提交后删文件，失败可在下次打开数据库重试。见 `deleteGarments()/cleanDeletedPhotos()`。 |

`WardrobeStore` 使用私有 `wardrobe.sqlite`；`writeImage()` 将照片以 PNG 写入 `getFilesDir()/photos`，数据库仅保存文件名；`image()` 用按采样率解码及约 12 MB 的 `LruCache` 读取。见 [`WardrobeStore.java`](app/src/main/java/com/smartwardrobe/local/WardrobeStore.java)。`SharedPreferences` 另存引导完成状态（`OnboardingGuide`）、中英文显示偏好（`UiLanguage`）、天气缓存及手动季节（`SeasonWeather`）；它们不是 `garment` 表中的用户账户。见 [`OnboardingGuide.java`](app/src/main/java/com/smartwardrobe/local/OnboardingGuide.java)、[`UiLanguage.java`](app/src/main/java/com/smartwardrobe/local/UiLanguage.java)、[`SeasonWeather.java`](app/src/main/java/com/smartwardrobe/local/SeasonWeather.java)。

**状态流转：**`dirty` 可由批量标待洗、穿着登记或换季送洗写入，由 `wash()/washToday()` 清除；`stored` 由收起／取出操作更新；`archived` 控制默认衣橱列表；`favorite` 控制收藏筛选。洗涤次数、穿着次数及最近日期不是简单递增字段，而由 `wash`、`history_garment`、`care_event` 汇总计算。见 [`WardrobeStore.state()/markDirty()/takeOut()/usage()/wear()`](app/src/main/java/com/smartwardrobe/local/WardrobeStore.java)、[`ClosetScreens.renderCare()/reminder()`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)。

## 4. 核心功能清单与接口／CRUD 实现

下表列出当前源码中能追踪到界面入口及处理路径的功能；本次未做设备验收。

| 模块 | 已有操作及核心证据 |
|---|---|
| 衣物建档 | 拍照、相册、批量选图、网购链接／截图、手动建档；识别后可编辑名称、类别、品牌、材质、季节、颜色。`ClosetScreens.showAddOptions()/importBatch()/Editor.save()`；[`ClosetScreens.java`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)。 |
| 照片编辑 | 衣物分割抠图、手动框选、笔刷补回、原图／处理图切换、照片取色。`Editor.identify()/manualCrop()/keepBrush()/pickPhotoColor()`；[`ClosetScreens.java`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)、[`KeepBrushView.java`](app/src/main/java/com/smartwardrobe/local/KeepBrushView.java)。 |
| 衣橱管理 | 列表、名称／品牌搜索、类别／颜色／季节筛选、收藏、归档、待洗标记、批量操作、带关联提示的删除。`ClosetScreens.home()/refreshList()/archive()/deleteSelected()`、`GarmentPicker.Filter.matches()`；[`ClosetScreens.java`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)、[`GarmentPicker.java`](app/src/main/java/com/smartwardrobe/local/GarmentPicker.java)。 |
| 洗护 | CameraX 实时洗标扫描或相册导入、OCR、符号候选核对及手动修改；按洗涤符号显示待洗组、登记已洗、撤销、补记和护理检查。`CareScanActivity.analyze()`、`ClosetScreens.Editor.scanLabel()/symbolPicker()`、`ClosetScreens.renderCare()/washToday()`；[`CareScanActivity.java`](app/src/main/java/com/smartwardrobe/local/CareScanActivity.java)、[`ClosetScreens.java`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)。 |
| 换季 | 天气或月份推算当前季节、手动选择、衣物季节标签、待洗／待唤醒／需护理／可直接穿分组及操作。`SeasonWeather.advice()`、`SeasonPolicy.temperatureSeason()`、`ClosetScreens.renderSeasonContent()`；[`SeasonWeather.java`](app/src/main/java/com/smartwardrobe/local/SeasonWeather.java)、[`ClosetScreens.java`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)。 |
| 穿搭 | 手动选衣进入画布、拖动／缩放／旋转／调整图层、撤销重做、草稿、保存及场景筛选；另有传感器控制的两件／三件搭配、锁定单品和随机组合。`OutfitScreens.Draft.render()/save()`、`OutfitCanvas.onTouchEvent()`、`MotionOutfitActivity.shuffle()/nameOutfit()`；[`OutfitScreens.java`](app/src/main/java/com/smartwardrobe/local/OutfitScreens.java)、[`OutfitCanvas.java`](app/src/main/java/com/smartwardrobe/local/OutfitCanvas.java)、[`MotionOutfitActivity.java`](app/src/main/java/com/smartwardrobe/local/MotionOutfitActivity.java)。 |
| 色彩与穿着 | 从衣物主色筛选同色系／邻近色／互补色／中性色单品并加入画布；登记或删除穿着记录、查看月历及统计。`OutfitScreens.Palette.render()/withDraft()/calendar()`；[`OutfitScreens.java`](app/src/main/java/com/smartwardrobe/local/OutfitScreens.java)。 |
| 辅助体验 | 首次使用引导、中文／英文显示切换。`OnboardingGuide.schedule()/showStep()`、`UiLanguage.setEnglish()`；[`OnboardingGuide.java`](app/src/main/java/com/smartwardrobe/local/OnboardingGuide.java)、[`UiLanguage.java`](app/src/main/java/com/smartwardrobe/local/UiLanguage.java)。 |

**接口形态。**独立服务器 API 端点：**代码中未实现**。本地数据访问集中在 `WardrobeStore`：衣物 `garments()/garment()/save()/archiveGarment()/deleteGarments()`；洗护 `saveCareLabel()/wash()/washToday()/undoWash()/checked()/usage()`；穿搭与历史 `outfits()/save(Outfit)/saveDraft()/saveOutfit()/wear()/history()/deleteHistory()`。见 [`WardrobeStore.java`](app/src/main/java/com/smartwardrobe/local/WardrobeStore.java)。外部网络请求只有客户端调用，例如 `SeasonWeather.fetch()` 请求 Open-Meteo，以及 `TaobaoImport` 读取商品网页和图片；它们不是本项目提供的 API 端点。见 [`SeasonWeather.java`](app/src/main/java/com/smartwardrobe/local/SeasonWeather.java)、[`TaobaoImport.java`](app/src/main/java/com/smartwardrobe/local/TaobaoImport.java)。

**主业务流水线的准确边界：**单张衣物照片经过 `MainActivity.onActivityResult()`、`ImageAnalysis.decode()`、`ClosetScreens.Editor.identify()` 后，`YoloGarment.detect()` 返回候选类别／抠图，`GarmentColors.read()` 返回颜色；用户再由 `Editor.save()` 写入 `WardrobeStore`。入库后，用户可以从 `Editor.moreActions()` 打开 `OutfitScreens.Palette`，按 `ImageAnalysis.matches()` 筛选已有单品并手动加入画布；也可以在 `MotionOutfitActivity.shuffle()` 中随机组合。**“上传照片后自动生成并按综合分数排序整套穿搭推荐”：代码中未实现。**见 [`ClosetScreens.java`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)、[`OutfitScreens.java`](app/src/main/java/com/smartwardrobe/local/OutfitScreens.java)、[`MotionOutfitActivity.java`](app/src/main/java/com/smartwardrobe/local/MotionOutfitActivity.java)。

## 5. 图像识别与色彩搭配推荐

### 图像识别

`ImageAnalysis.decode()` 将导入图片较长边限制在 **1800 像素**。`YoloGarment.detect()` 把图像按比例缩放到 **416×416**、用值 `114/255` 补边，输入本地 `garment.onnx`；过滤置信度低于 **0.25** 的检测，依据分割 mask 选最大衣物区域，并对特定袖片／裤腿检测做合并，输出透明背景抠图、类别、置信度及原图偏移。类别是代码中的固定 `TYPES` 映射。见 [`ImageAnalysis.java`](app/src/main/java/com/smartwardrobe/local/ImageAnalysis.java)。识别失败时 `ClosetScreens.Editor.identify()` 保留原图路径并让用户继续编辑；不会凭空给出类别。见 [`ClosetScreens.java`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)。

洗标使用另一条链：`YoloCareSymbols.detect()` 对图像灰度化、缩放并居中放入 **640×640** 输入；本地 ONNX 推理阈值 **0.60**，按同类重叠框做过滤；`care-classes.tsv` 决定哪些类别提供自动候选。`ImageAnalysis.BundledText.read()` 使用 ML Kit 中文文字识别，`ClosetScreens.Editor.symbolPicker()` 要求用户核对或手动选择后才采用结果。**云端识别 API：代码中未实现。**见 [`YoloCareSymbols.java`](app/src/main/java/com/smartwardrobe/local/YoloCareSymbols.java)、[`care-classes.tsv`](app/src/main/assets/care-classes.tsv)、[`ImageAnalysis.java`](app/src/main/java/com/smartwardrobe/local/ImageAnalysis.java)、[`ClosetScreens.java`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)。

### 颜色提取与匹配公式

`GarmentColors.read()` 将待分析图缩至较长边 **144 像素**。有抠图时只采样 alpha ≥ **235** 的像素；没有抠图时，`plainBackground()` 尝试从边缘颜色做 Lab 距离阈值 **15²** 的连通背景排除；若背景判断失败且图片没有经过手动裁剪，就返回空颜色列表，避免把复杂背景直接当衣物颜色。随后优先采样远离边缘的内部像素。见 [`GarmentColors.java`](app/src/main/java/com/smartwardrobe/local/GarmentColors.java)。

`GarmentColors.cluster()` 先把 RGB 转为 Lab 并分箱，最多选择 **3** 个相距至少 `22²` 的初始中心，迭代 **9** 次分组；聚类距离为 **`(0.58×ΔL)² + (Δa)² + (Δb)²`**。低于样本 **9%** 的组被丢弃，每组用各 RGB 通道中位数作为显示色，再按像素占比排序，首项为主色。`ImageAnalysis.colorName()` 另结合 HSV 和 Lab 给出“黑／白／灰／米／棕”等名称。这里的 `0.58` 是提色聚类距离的亮度权重，不能写成“穿搭推荐权重”。见 [`GarmentColors.java`](app/src/main/java/com/smartwardrobe/local/GarmentColors.java)、[`ImageAnalysis.java`](app/src/main/java/com/smartwardrobe/local/ImageAnalysis.java)。

实际“配色建议”是 `ImageAnalysis.matches(base,candidate,direction)` 的**布尔筛选**，不是带权重的排名模型：候选饱和度 `<0.17` 或明度 `<0.20` 被视作中性色；非中性色基准的同色系要求色相差 `≤18°`，邻近色为 `(18°,55°]`，互补色为 `≥145°`；中性色方向还接纳命名为“米色”的候选。基准色本身为中性色时，同色系匹配其他中性色。`OutfitScreens.Palette.render()` 再按类别、所选颜色和基准衣物排除条件筛出单品。**综合打分公式、权重系数、学习用户偏好的排序器：代码中未实现。**见 [`ImageAnalysis.java`](app/src/main/java/com/smartwardrobe/local/ImageAnalysis.java)、[`OutfitScreens.java`](app/src/main/java/com/smartwardrobe/local/OutfitScreens.java)。

边界处理有明确代码：无衣橱颜色时色盘显示“暂无颜色”，基准衣物无色时提示先添加，筛完无单品时显示“无匹配单品”；用户可在档案页从照片重新取色或手工编辑 RGB、名称、占比、主色。体感页若没有可移动的候选，只给触觉反馈，不生成结果。见 [`OutfitScreens.java`](app/src/main/java/com/smartwardrobe/local/OutfitScreens.java)、[`ClosetScreens.java`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)、[`MotionOutfitActivity.java`](app/src/main/java/com/smartwardrobe/local/MotionOutfitActivity.java)。

## 6. 前端界面、导航与交互体验

**顶层只有三个注册的 Activity**：`MainActivity`、`CareScanActivity`、`MotionOutfitActivity`。代码中未实现 Compose 页面；`CareScanActivity` 虽继承 `FragmentActivity`，本仓库未找到实际 `Fragment` 页面类。见 [`AndroidManifest.xml`](app/src/main/AndroidManifest.xml)、[`MainActivity.java`](app/src/main/java/com/smartwardrobe/local/MainActivity.java)、[`CareScanActivity.java`](app/src/main/java/com/smartwardrobe/local/CareScanActivity.java)。

| 视图 | 展示及主要操作 |
|---|---|
| 衣橱主页／档案／归档 | 衣物卡片、筛选、收藏、批量操作；档案内有“档案／洗护／记录”三页签、照片、字段、颜色和历史。`ClosetScreens.home()/archive()/Editor.render()`；[`ClosetScreens.java`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)。 |
| 洗护页／换季页 | 待洗数量、洗涤符号分组、洁净度、护理提醒；换季时显示待洗、待唤醒及可穿状态和相应动作。`ClosetScreens.care()/season()/renderSeasonContent()`；[`ClosetScreens.java`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)。 |
| 穿搭集合／画布／衣橱色盘 | 已保存穿搭及场景筛选；画布编辑图层；色盘筛选衣橱单品并加入画布。`OutfitScreens.collection()/Draft.render()/Palette.render()`；[`OutfitScreens.java`](app/src/main/java/com/smartwardrobe/local/OutfitScreens.java)。 |
| 日历 | 月历、当天穿着记录、从衣橱选单品或已有穿搭登记、删除记录及中英文切换。`OutfitScreens.calendar()/registerSelectedDay()`；[`OutfitScreens.java`](app/src/main/java/com/smartwardrobe/local/OutfitScreens.java)。 |
| 洗标相机 | 取景框、实时候选、补光／变焦、相册入口、核对结果。`CareScanActivity.buildView()/startCamera()/analyze()`；[`CareScanActivity.java`](app/src/main/java/com/smartwardrobe/local/CareScanActivity.java)。 |
| 体感搭配 | 上装／下装／外套轮盘、两件／三件模式、筛选、锁定、校准、摇动或按钮随机、保存。`MotionOutfitActivity.onSensorChanged()/rebuildPools()/shuffle()`；[`MotionOutfitActivity.java`](app/src/main/java/com/smartwardrobe/local/MotionOutfitActivity.java)。 |

`MainActivity.openTab()` 将底部“衣橱／洗护／穿搭／日历”映射到页面方法；`page()` 保存页面键、返回路径和滚动位置，次级页面通过回调返回。UI 状态主要存在 Activity／页面对象字段，必要状态存入 `Bundle`，穿搭草稿由 `WardrobeStore.saveDraft()` 持久化；天气、语言和引导用 `SharedPreferences`。**统一 ViewModel、全局状态仓库或声明式状态流：代码中未实现。**见 [`MainActivity.java`](app/src/main/java/com/smartwardrobe/local/MainActivity.java)、[`WardrobeStore.java`](app/src/main/java/com/smartwardrobe/local/WardrobeStore.java)。

可用性和容错包括：`MainActivity.task()` 的加载指示与失败提示；`Editor.save()` 的必填校验；识别失败后的原图、手动裁剪／取色和洗标手动确认；`MainActivity.undoNotice()/confirmDestructive()` 及画布撤销重做；多处空状态和 `contentDescription`。见 [`MainActivity.java`](app/src/main/java/com/smartwardrobe/local/MainActivity.java)、[`ClosetScreens.java`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)、[`OutfitScreens.java`](app/src/main/java/com/smartwardrobe/local/OutfitScreens.java)。洗护页有洁净度、换季页有可穿比例等统计展示，见 `ClosetScreens.renderCare()/seasonSummary()`；**独立数据分析看板和深色主题切换：代码中未实现**，当前主题配置为亮色 [`styles.xml`](app/src/main/res/values/styles.xml)。

## 7. 现状审计：未完善点、协同风险、上下文及测试

**未实现与硬编码。**审计时当前 `app/` Java 和 `model/` Python 中没有检出 `TODO`／`FIXME` 标记；这只能说明没有这些文字标记，不能证明没有缺陷。衣物类别映射、色相阈值、护理提示、换季阈值等写在 `ImageAnalysis.TYPES/matches()`、`MainActivity.TYPES`、`ClosetScreens.reminder()/renderSeasonContent()`、`SeasonPolicy.temperatureSeason()` 中。**自动生成并评分排序整套穿搭、远程账户／同步、系统日历读写、独立后端：代码中未实现。**见 [`ImageAnalysis.java`](app/src/main/java/com/smartwardrobe/local/ImageAnalysis.java)、[`MainActivity.java`](app/src/main/java/com/smartwardrobe/local/MainActivity.java)、[`ClosetScreens.java`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)、[`SeasonPolicy.java`](app/src/main/java/com/smartwardrobe/local/SeasonPolicy.java)、[`OutfitScreens.java`](app/src/main/java/com/smartwardrobe/local/OutfitScreens.java)、[`AndroidManifest.xml`](app/src/main/AndroidManifest.xml)。

**跨模块风险：以下是由源码得出的推断，并非本次故障复现。**

- 分割失败时 `ClosetScreens.Editor.identify()` 改用原图；若 `GarmentColors.plainBackground()` 也无法认出背景且未手动裁剪，颜色会为空，后续 `OutfitScreens.Palette.suggest()` 就缺少基准色。见 [`ClosetScreens.java`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)、[`GarmentColors.java`](app/src/main/java/com/smartwardrobe/local/GarmentColors.java)、[`OutfitScreens.java`](app/src/main/java/com/smartwardrobe/local/OutfitScreens.java)。
- 洗护分组只取 `garment.symbols` 中的洗涤组首个符号，`ClosetScreens.canBatch()` 仅排除“未标注洗标”和“不可水洗”。漂白、干燥、材质等没有进入同组判定，因此“同组”不能作为完整的混洗安全保证。见 [`ClosetScreens.renderCare()/canBatch()`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)。
- 配色页从 `db.garments()` 取衣物，排除了归档项，但 `OutfitScreens.Palette.render()` 的循环未检查 `dirty/stored`；体感页 `MotionOutfitActivity.rebuildPools()` 排除 `stored`，也未排除 `dirty`。因此两处候选资格并不一致。见 [`OutfitScreens.java`](app/src/main/java/com/smartwardrobe/local/OutfitScreens.java)、[`MotionOutfitActivity.java`](app/src/main/java/com/smartwardrobe/local/MotionOutfitActivity.java)。
- `ClosetScreens` 和 `OutfitScreens` 同时负责视图拼装、业务判断和部分直接数据库调用，界面刷新依赖显式重绘／缓存失效；列表读取还会在 `WardrobeStore.readGarment()` 中逐件查询颜色。这是维护与大衣橱性能风险，本次未测得卡顿。见 [`ClosetScreens.java`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)、[`WardrobeStore.java`](app/src/main/java/com/smartwardrobe/local/WardrobeStore.java)。
- 照片导入先限至 1800 像素，但 `WardrobeStore.writeImage()` 持久化使用 PNG；大量衣物可能增加本地存储，实际占用需用样本实测。见 [`ImageAnalysis.decode()`](app/src/main/java/com/smartwardrobe/local/ImageAnalysis.java)、[`WardrobeStore.writeImage()`](app/src/main/java/com/smartwardrobe/local/WardrobeStore.java)。

**上下文感知。**已使用粗略定位和 Open-Meteo 三日温度；无权限、离线或缓存不可用时按月份回退，也可手动设季节。已使用手机重力／加速度传感器控制穿搭；已根据洗涤记录、最近穿着／护理日期和建档日期生成提醒。**系统日历集成：代码中未实现**，`OutfitScreens.calendar()` 读取的是本项目 SQLite `history`。见 [`SeasonWeather.java`](app/src/main/java/com/smartwardrobe/local/SeasonWeather.java)、[`SeasonPolicy.java`](app/src/main/java/com/smartwardrobe/local/SeasonPolicy.java)、[`MotionOutfitActivity.java`](app/src/main/java/com/smartwardrobe/local/MotionOutfitActivity.java)、[`ClosetScreens.java`](app/src/main/java/com/smartwardrobe/local/ClosetScreens.java)、[`OutfitScreens.java`](app/src/main/java/com/smartwardrobe/local/OutfitScreens.java)。

**隐私安全。**照片在应用私有目录，拍照临时文件经限定 `cache-path` 的 `FileProvider` 提供给相机；Manifest 设 `allowBackup="false"`、`usesCleartextTraffic="false"`，非入口 Activity 不导出。天气请求使用 HTTPS，定位坐标在请求前取到小数点后两位；淘宝导入对商品页和图片域名／HTTPS 做限制。**账户登录、数据库或照片的应用层加密：代码中未实现。**见 [`WardrobeStore.java`](app/src/main/java/com/smartwardrobe/local/WardrobeStore.java)、[`AndroidManifest.xml`](app/src/main/AndroidManifest.xml)、[`capture_paths.xml`](app/src/main/res/xml/capture_paths.xml)、[`SeasonWeather.java`](app/src/main/java/com/smartwardrobe/local/SeasonWeather.java)、[`TaobaoImport.java`](app/src/main/java/com/smartwardrobe/local/TaobaoImport.java)。

**测试现状。**审计时当前工作树没有 `app/src/test/`、`app/src/androidTest/` 或实际存在的 `e2e_tests/` 测试文件，故**当前工作树中的自动化测试：代码中未实现／不存在**。`git status` 显示版本库原来跟踪的 `e2e_tests/OutfitMotionTest.java`、`SeasonPolicyTest.java`、Maestro YAML 及多份 Python 设备测试脚本均处于已删除但未提交状态；历史版 `e2e_tests/README.md` 描述过模拟器 UI、SQLite、洗护和引导验证，但不能把这些已删除脚本写成当前可运行的测试套件。本次没有执行构建或测试。
