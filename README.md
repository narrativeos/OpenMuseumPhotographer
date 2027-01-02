# 博物摄影 · OpenMuseumPhotographer

博物馆**现场拍摄端**（OpenMuseum 两仓契约的拍摄面）。Open Camera 底仓 + 自建博物馆模块
（`app/src/main/java/net/sourceforge/opencamera/museum/`）：Camera2 自持管线 + Compose overlay，
在馆内把该拍的拍全、拍对。

- 家族：narrativeos（gitea.jiulu.ltd）
- 底仓：Open Camera（GPL-3.0 底仓 + 仓内博物馆扩展）
- 上游契约：[docs/two-repo-contract.md](docs/two-repo-contract.md)

## 两仓职责切分（主人 12-30 定调 · 此处为摘要 · 正典见契约）

**本仓 OpenMuseumPhotographer（博物摄影）＝现场拍摄端**

- 实时检测 + 引导锁定（Camera2/自持管线 + Compose overlay）
- 拍摄策略指示：展签/展品角色引导序（overview → artwork → label）
- 高光/光斑实时检测 → 提示多角度补拍
- 展签 OCR 现场对齐（展品为次/展签为主的拍法）
- 出片即存本地 + 元数据 JSON 随件

**OpenMuseumCapture（采诗官）＝拍后图像标准化工作站**

- 批量导入实拍照 → 质量复检（清晰度/曝光/反光三指标）→ 台账匹配完善 → 图像标准化 → MDP 导出

两仓接缝只有一个：**JPG + 元数据 JSON**（role/shotId/angleNote/timestamp/labelText 等，
字段清单见契约）。契约文件两仓各一份，内容一致，改则成对改。

→ 全文：[docs/two-repo-contract.md](docs/two-repo-contract.md)

## 仓内模块（museum 包）

| 文件 | 职责 |
|---|---|
| `MuseumGuide.kt` | 引导序编排、角色指示、拍摄闭环提示 |
| `TargetDetector.kt` / `TargetBoxes.kt` | 实时目标检测（展签/展品）与锁定框 |
| `MultiAngle.kt` | 高光/光斑多角度补拍备注（`angleNote`） |
| `Ledger.kt` | 台账 + 展签 OCR 对齐（采撷君 `js/ledger.js` 的 Kotlin 移植） |
| `Metrics.kt` | 实时三指标纯计算 |
| `PhotoStore.kt` | 即拍即存：相册 + `photography/photos.json` 元数据随件 |
| `Pano.kt` | 间级全景缺席检测 |
| `MuseumOverlay.kt` / `ArtisticGuidance.kt` | Compose overlay 与视觉引导 |

## 构建

Open Camera 底仓标准流程：

```sh
./gradlew assembleDebug
```