# 两仓职责切分契约（two-repo-contract）

> 本文件在 **OpenMuseumPhotographer** 与 **OpenMuseumCapture** 两仓各放一份，**内容一致**。
> 改任何一侧必须同步另一侧——两仓各一次 commit，成对出现，不单边改。
> 切分定义以主人 2026-12-30 定调为准，仓内 README 只放摘要与链接。

## 切分总览

| 仓 | 定位 | 一句话 |
|---|---|---|
| **OpenMuseumPhotographer**（博物摄影） | 现场拍摄端 | 在馆内把该拍的拍全、拍对 |
| **OpenMuseumCapture**（采诗官） | 拍后图像标准化工作站 | 把拍回来的照片整理成标准件 |

## OpenMuseumPhotographer（博物摄影）＝现场拍摄端

- 实时检测 + 引导锁定（Camera2/自持管线 + Compose overlay）
- 拍摄策略指示：展签/展品角色引导序（overview → artwork → label）
- 高光/光斑实时检测 → 提示多角度补拍
- 展签 OCR 现场对齐（展品为次/展签为主的拍法）
- 出片即存本地 + 元数据 JSON 随件

## OpenMuseumCapture（采诗官）＝拍后图像标准化工作站

- 批量导入实拍照
- 质量复检（三指标：清晰度/曝光/反光）
- 台账匹配完善（OCR + 检测 → 角色挂账）
- 图像标准化（裁切/校正/色彩归一）
- MDP 导出（validate_pack 出口）

## 接缝格式：JPG + 元数据 JSON

现场端的产出、工作站端的进料，接缝只有一个：**JPG 原件 + 随件元数据 JSON**。
不上传云端，不新造协议——现场端写本地清单（`photos.json`），工作站端读入台账。

契约字段清单（字段名以此表为准）：

| 字段 | 含义 | 现行实现对应 |
|---|---|---|
| `role` | 拍法角色：`overview` / `artwork` / `label`，缺省 `artwork` | 两侧同名 `role` |
| `shotId` | 拍摄件唯一 ID | 现场端 `Record.id`；工作站端 `capture_id` |
| `angleNote` | 多角度补拍角度备注（首拍空；补拍标角度意图） | 现场端 `Record.angleNote` |
| `timestamp` | 拍摄时间 | 现场端 `ts`；工作站端 `captured_at` |
| `labelText` | 展签 OCR 文本（label 角色件才有；OCR 失败留空不挡流程） | 现场端台账 `ocrText`；工作站端 `ocr_text` |

随行辅助字段（两侧已有，一并入契约，语义不改）：

- `kind`：件级 `piece` / 间级 `pano`（`panorama`）/ 走级 `walk` / 连拍 `burst` 标记
- `artwork_id`：台账挂账条目 ID（工作站端按它补全出处，serve 端按它取讲解）
- `hall` / `artwork` / `shelf_label`：出处三件套（展厅/展品名/展品牌号）
- `corrected`：透视校正标记（工作站端标准化产物回写）

规则：

1. 字段**只增不改名**：新增字段两仓同步登记本表；改名须两仓同改。
2. 元数据随件走：JPG 与 JSON 同行不分家，任一端拿到的是同一套字段。
3. `role` 判定权在现场端（拍摄时按引导序标注），工作站端可复检修正但不改角色语义。

## 变更规则

- 契约改动 = 两仓各一次 commit，成对落地，SHA 在任务里成对报。
- 决策出处：主人 2026-12-30 口谕 + vault 决策记录；本文件是仓内唯一正典。