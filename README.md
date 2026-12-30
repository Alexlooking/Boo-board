<div align="center">

<img src="android/app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png" width="96" height="96" alt="Boo-board Logo" />

# Boo-board

**面向端侧离线运行的 12.6M 超小参数个性化输入法（Android 优先 · 简/繁/英融合 · 仿 Gboard 交互）**

[![Android APK CI](https://github.com/Alexlooking/Boo-board/actions/workflows/build-android-apk.yml/badge.svg)](https://github.com/Alexlooking/Boo-board/actions/workflows/build-android-apk.yml)
[![GitHub Release](https://img.shields.io/github/v/release/Alexlooking/Boo-board?style=flat-square&color=5C97F5)](https://github.com/Alexlooking/Boo-board/releases/latest)
![Platform](https://img.shields.io/badge/Android-API%2026%2B-3DDC84?style=flat-square)
![Model](https://img.shields.io/badge/Model-12.6M%20INT8%20ONNX-FF6F00?style=flat-square)
![Emoji](https://img.shields.io/badge/Emoji-Unicode%2016.0-FBBC04?style=flat-square)

[项目简介](#项目简介) · [核心特色](#核心特色) · [架构与体积](#系统架构与资产体积) · [实测数据](#实测数据) · [安装指引](#安装与使用指引) · [更新日志](CHANGELOG.md) · [词库署名与路线图](#开源词库与数据署名)

</div>

---

## 项目简介

**Boo-board** 是一个从零训练超小参数语言模型、主打**端侧完全离线低延迟推理**与**个人用语习惯自适应**的输入法项目。整个端侧资源包预算控制在 **80–100 MB** 上限内（当前 **V3 双层离线资产包 `tinyime_assets_v3.zip` 压缩后约 `60.34 MB`**，核心模型仅 **15.61 MB**），当前已完成并持续迭代 **Android 客户端（`v2.4.0`）**，后续将向 macOS 与 Windows 扩展。

与依赖云端重度大模型预测或固定静态词库的常规方案不同，Boo-board 采用**「L1 内存热词 + L2 百万级模糊音 SQLite 扩展库 + 端侧 12.6M 神经网络异步重排 + 本地私有词频自学习」**架构：在保持毫秒级首拍响应与低内存占用的同时，覆盖百万专有名词与多音字读法，并让个人高频词与群聊习惯始终留在本地设备。

---

## 核心特色

### 1. 端侧双层百万词库与低延迟解码引擎
- **双层混合词库（L1 + L2）**：
  - **L1 内存热词层**：常驻 `15 万` 高频中文词条、`24,076` 个通用与扩展单字、全量 Unicode `Unihan` 多音单字（`10,480` 字 / `778` 多音字 / `11,300` 读音对）、口语/通用二元组、渐进前缀索引 `prefixIndex` 与个人 L1 习惯词库/二元组表，负责统一量纲下的整句 DP、渐进补全与全简混拼，保证毫秒级首拍召回。
  - **L2 百万级只读 SQLite 扩展层**：基于 `WITHOUT ROWID` 聚簇索引与内存映射（`mmap` + LRU 缓存）保存 **`1,888,898`** 条扩展词条与 **`1,231,608`** 条原生模糊音映射（含专有名词、地名、名人、多音词组），仅在首次升级时后台原子解压，整串精确与模糊匹配及长句批量 span 召回均免除内层循环频繁查盘开销。
- **干净语境驱动的异步神经重排（不卡按键）**：多音节或存在明确前文汉字语境时，先剥离未上屏拼音字母并将干净上文传给后台单线程的 **12.6M INT8 ONNX Transformer**（`6L / d_model=384 / 6H / 2KV GQA / SwiGLU / RoPE / Tied Embedding`，`vocab=8192`）在 `160 ms` 预算内对 Top-6 候选异步重排，并显式保留模糊音隔离罚分；无前文的短词则免于无效百科偏置覆盖。
- **上屏后下一词连续联想**：选词上屏后自动结合个人二元组与口语搭配展示后续候选词，支持连点成句与一键退回工具栏。

### 2. 三语融合与容错输入
- **全拼 + 全量模糊音 + QWERTY 邻键容错 + 首字母简拼**：内置常见声韵母模糊音（`z/zh`、`c/ch`、`s/sh`、`an/ang`、`en/eng`、`in/ing`）、可选扩展模糊音（`l↔n`、`f↔h`、`r↔l`），已同时覆盖 L1 热词与 **L2 百万级只读扩展词库**；并内置离线 QWERTY 空间邻键与换位容错纠错（支持如 `zjeli→这里`、`vuhao→不好`、`nihoa→你好` 等）。
- **生僻字单字逐段组词与自动记忆**：展开面板支持**「仅单字」**过滤，对冷门字或自造梗可逐字点选上屏；连续完整输入后自动记入本地 L1 个人词库，并在 2 秒内回删时自动降权惩罚误上屏词条。
- **简体 / 繁体 / 基础英文切换**：简体主力自研模型搭配按需加载的 **OpenCC `s2tw`（156,717 条繁简转换规则）** 及基础英文词典，支持工具栏一键切换 `简 / 繁` 与 `中 / En`。

### 3. 仿 Gboard 多形态键盘、Emoji 与分类符号页
- **暗/亮色自适应 5 行 Gboard 样式**：对齐日常打字比例的数字顶栏、上滑输入标点、空格键左右滑动移动光标、全宽扁平候选栏与顶部浮动拼音标签。
- **多形态自适应布局**：支持自由高度调节（`220–360 dp`）、左右单手模式，以及**小窗模式自动识别与悬浮切换**（检测 HyperOS/Android 自由小窗自动进入 `18dp` 圆角悬浮卡片；离开小窗后自动恢复常规停靠模式），并支持底部 `⤡` 手柄与设置滑块进行 **`72%–138%` 锁比例拖拽缩放**与横竖屏独立坐标记忆。
- **剪贴板、Unicode 16.0 Emoji、离线联想与 `Ω` 符号面板**：内置支持置顶与一键清空非置顶项的剪贴板卡片；Emoji 面板集成官方 **Unicode Emoji 16.0** 全量数据（10 个 Tab、1,906 个基础 Emoji、323 项 5 档肤色长按选择），支持根据中文拼音与词意在候选栏首屏即时联想 `1–2` 个相关 Emoji；长词组采用仿 Gboard 首候选无省略全览 + 短前缀/单字混排网格；顶部工具栏新增 **`Ω` 分类 Unicode 符号页**（常用 + 11 个分类共 **658 个符号**）。

### 4. 严格隐私边界与本地自学习
- **本地离线导入/导出**：支持在 App 内完全离线导入自定义 `.onnx` 模型、`.db` 私有扩展词库或 `.tsv` / `.zip` 个人词表包，以及一键将本机累积的个人习惯词库导出为 `.tsv` 备份，覆盖升级或更换设备不丢失词频记忆。
- **敏感输入框自动无痕**：遇到系统密码框或敏感输入类型时，自动切换为 **`🔒 无痕`** 状态，强制关闭个人词频写入、神经上下文缓存与联网搜词。
- **节制且脱敏的联网补全（可选开关）**：在开启「自动联网搜词」且非密码框时，仅将纯小写 ASCII 拼音发送至公开拼音建议源，对长拼音严格过滤单字噪声并将单次云端补全严格限制在 **1–2 条全匹配候选**，不淹没本地与个人词库。

---

## 系统架构与资产体积

```mermaid
flowchart LR
    A["拼音 / 模糊音 / 简拼输入"] --> B1["L1 内存热词（15万）· Bigram · L1 个人库"]
    A --> B2["L2 百万扩展库（188万词 / 123万模糊音 SQLite）"]
    B1 -->|"毫秒级首拍直出"| C["候选栏与展开网格"]
    B2 -->|"整串 + 批量 Span 融合"| C
    C -->|"长度 ≥ 4，85 ms 防抖"| D["12.6M INT8 ONNX 异步重排"]
    A -.->|"可选：仅纯 ASCII 拼音"| E["联网生僻词补全（限 1–2 条）"]
    D --> C
    E --> C
    C --> F["OpenCC s2tw 按需繁简转换"]
    F --> G["上屏提交 & L1 自学习 / 2s 回删惩罚"]
```

### 端侧离线资产明细

| 资源文件 | 作用说明 | 大小 / 规模 |
|---|---|---|
| `tinyime_fast12m_int8.onnx` | 从零训练的 12.6M 端侧 INT8 神经重排模型 | `15.61 MB`（6L / d=384 / 8192 词表） |
| `lexicon_zh_clean.tsv.gzbin` | L1 高频简体热词 + `24,076` 单字底座 | `1.79 MB`（`150,000` 热词 + `24,076` 单字） |
| `ext_lexicon.db.gzbin` | L2 只读 SQLite 百万扩展词库（首次启动后台解压约 `88.71 MB`） | `38.80 MB`（`1,888,898` 词 + `1,231,608` 模糊音） |
| `polyphone_chars.tsv` | Unicode `Unihan` 全量多音单字补丁（仓内内置） | `111.4 KB`（`10,480` 字 / `778` 多音字） |
| `proper_nouns_polyphones.tsv` | 精选专有名词、易错多音与口语高频词组（仓内内置） | `~20 KB`（`969` 条） |
| `bigram_zh.tsv.gzbin` / `colloquial_bigrams.tsv` | 二元统计语言模型与日常口语二元补充表（含上屏后续词联想） | `5.53 MB`（端侧融合约 `105,000` 条二元组） |
| `lexicon_en.tsv.gzbin` | 基础英文词典（用于 `En / 中` 英文输入） | `0.25 MB`（端侧载入 `30,000` 词） |
| `opencc_s2tw.tsv.gzbin` | 简转繁映射表（切换繁体时懒加载） | `156,717` 条规则 |
| `vocab_8192.json` | 端侧神经网络字符词表（语料覆盖率 100%） | `8,192` tokens |
| `unicode_emoji.tsv` / `emoji_keywords_zh.tsv` / `unicode_symbols.tsv` | 官方 Unicode Emoji 16.0、CLDR 中文关键词联想与分类符号集（仓内内置） | `51.5 KB`（1,906 Emoji）/ `84.1 KB`（5,066 联想）/ `2.4 KB`（658 符号） |

> V3 离线资产压缩包 `tinyime_assets_v3.zip` 合计 **`60.34 MB`**，仍在 **80–100 MB** 预设端侧资产包预算内；若离线导入自定义微调模型或私有扩展 `.db`，也仅在本地替换或并挂读取，不回传云端。

---

## 实测数据

### 1. 通用 20 句日常口语盲测（Google Colab CPU · Top-4 重排 A/B 对比）

| 方案 | 模型体积 | Top-1 准确率 | Top-3 准确率 | 单句重排耗时（平均 / P95） |
|---|---|---|---|---|
| 纯统计基线（Lexicon + Bigram） | `—` | `50% (10/20)` | `—` | `2.31 ms` / `3.50 ms` |
| V2 26M INT8 ONNX | `29.82 MB` | `80% (16/20)` | `95% (19/20)` | `10.5 ms` / `13.4 ms` |
| **V2 12.6M 极速版（当前主力）** | **`15.61 MB`** | **`90% (18/20)`** | **`95% (19/20)`** | **`7.2 ms`** / **`9.5 ms`** |

### 2. Android 真机诊断参考（V2 基座 · Xiaomi `SDK 37 · arm64-v8a`）
- **首拍统计召回**：平均 **`1.90 ms`**（P95 **`7.14 ms`**）
- **12.6M ONNX 神经重排**：平均 **`35.2 ms`**（P95 **`44.6 ms`**，超时 `0`）
- **触控响应峰值**：`11.26 ms`
- **引擎冷启动初始化**：约 **`3.3 s`**（一次性加载词库与 ONNX 会话，初始化后常驻复用）

---

## 安装与使用指引

### 方式一：直接下载 GitHub Releases 正式版 APK（推荐）

1. 前往本仓库的 [GitHub Releases 页面](https://github.com/Alexlooking/Boo-board/releases/latest)，下载最新正式版 APK（开发预览包也可在 [Actions 构建页](https://github.com/Alexlooking/Boo-board/actions/workflows/build-android-apk.yml) 底部 Artifacts 获取）。
2. 将 `.apk` 发送到 Android 手机（要求 **Android 8.0 / API 26+**，支持 `arm64-v8a` 与 `armeabi-v7a`）完成安装。
3. 打开手机桌面上的 **Boo-board** 图标，依次点击：
   - **第 1 步：在系统设置中勾选启用 Boo-board**
   - **第 2 步：将默认输入法切换为 Boo-board**
   即可在微信等任意输入框中使用。

### 方式二：Fork 仓库并在云端自行构建（无需本地 Android Studio）

本项目的 [GitHub Actions 工作流](.github/workflows/build-android-apk.yml) 会在云端自动完成资产注入、PKCS12 签名与 APK 打包：

1. **准备模型资产 Release**：
   - 运行本地构建脚本（`scripts/build_v3_lexicon.py`）编译或从上游仓库获取 `tinyime_assets_v3.zip`，并上传到你 Fork 仓库的 GitHub **Release** 中；或者在仓库 **Settings -> Variables** 添加变量 `TINYIME_ASSETS_URL` 指向该 zip 直链。
2. **配置固定签名 Secrets（强烈建议，保证后续可直接覆盖升级）**：
   - 若未配置固定签名，GitHub Actions 每次会生成临时签名导致升级新版本时提示「签名不一致」。
   - 在 macOS / Linux 本地用 `openssl` 生成一个 PKCS12 签名证书并转为 Base64（请自行替换 `<YOUR_STRONG_PASSWORD>`）：
     ```bash
     openssl req -x509 -newkey rsa:2048 -keyout booboard_key.pem -out booboard_cert.pem -days 3650 -nodes -subj "/CN=Boo-board"
     openssl pkcs12 -export -in booboard_cert.pem -inkey booboard_key.pem -out booboard_signing.p12 -name booboard -certpbe AES-256-CBC -keypbe AES-256-CBC -macalg sha256 -passout pass:<YOUR_STRONG_PASSWORD>
     base64 -i booboard_signing.p12 | tr -d '\n' > booboard_signing.b64.txt
     ```
   - 在仓库 **Settings -> Secrets and variables -> Actions** 添加：
     - Secret `BOOBOARD_KEYSTORE_B64`：`booboard_signing.b64.txt` 的内容
     - Secret `BOOBOARD_KEYSTORE_PASSWORD`：上面使用的密码
     - Variable `BOOBOARD_KEY_ALIAS`（可选，默认 `booboard`）
   - 切勿将 `.p12`、`.pem`、`.b64.txt` 提交到 Git 仓库（`local_signing/` 与 `*.p12` 已加入 `.gitignore`）。
3. **触发构建**：推送代码至 `main` 分支，或在 Actions 页面点击 **Run workflow**，等待约 2–4 分钟即可获取成品 APK。

### 从旧签名版本无损迁移个人词库

如果手机上曾安装旧的临时签名版本（如 `v0.5.1` 及以前），覆盖安装固定签名新版时会提示签名冲突：
1. **先不要直接卸载**：打开旧版 **Boo-board** 设置页，点击 **「导出本地个人词库备份 (.tsv)」** 保存至手机本地文件（如 `booboard_user_dict_backup.tsv`）。
2. 卸载旧版后，安装固定签名的新版 `.apk`。
3. 打开新版设置页，点击 **「导入私有微调模型 / 个人词库包 (.zip / .tsv)」**，选择刚导出的 `.tsv` 即可无损恢复（后续同固定签名的版本更新均支持直接覆盖安装，无需再卸载）。

---

## 仓库目录结构

```text
Boo-board/
├── .github/workflows/
│   └── build-android-apk.yml          # 云端自动拉取 V3 资产、签名并构建 APK
├── android/
│   └── app/
│       ├── build.gradle.kts           # Android 构建配置（API 26–34，ONNX Runtime 1.20.0）
│       └── src/main/
│           ├── assets/
│           │   ├── dict/              # Unihan 多音单字与精选专名多音词表
│           │   └── emoji/             # 官方 Unicode 16.0 Emoji 与分类符号表
│           ├── java/com/tinyime/android/
│           │   ├── TinyImeService.kt  # InputMethodService 主控与前后台解码调度
│           │   ├── SmallWindowDetector.kt  # 小窗/自由窗口多信号识别器
│           │   ├── InputHostHelper.kt # 密码框检测与窗口 Insets 裁切
│           │   ├── SettingsActivity.kt     # 引导、参数开关、离线包导入/导出与诊断
│           │   ├── engine/            # ImeEngine · PinyinDecoder · ExtLexiconDb · ONNX · OpenCC · Cloud · SQLite
│           │   └── ui/                # 仿 Gboard 自绘键盘 · 悬浮缩放 · 剪贴板 · Emoji · Unicode 符号面板
│           └── res/                   # 暗/亮双色主题、全套布局与 Bangboo 自适应图标
├── eval/
│   └── benchmark_seed.jsonl           # 30 条中文口语/简拼/繁简/英文基础评测集
├── prototype/
│   └── tiny_ime_cli.py                # Phase 0 本地命令行输入法沙盘
├── scripts/                           # V3 双层百万词库编译器 · Unihan 多音字 · Unicode 16.0 Emoji 构建脚本
├── PROJECT_DESIGN.md                  # 完整项目规划书与端侧架构设计文档
└── README.md
```

---

## 开源词库与数据署名

本项目离线词库、多音字校准及符号数据整合了以下优秀开源项目与开放标准，按各自许可协议使用与署名：

| 数据来源 | 用途 | 开源协议 |
|---|---|---|
| [`amzxyz/rime_wanxiang`](https://github.com/amzxyz/rime_wanxiang) | 基础/多音/地名/名人/艺人拼音词库与单字表扩展来源 | **CC-BY-4.0** |
| [`mozillazg/phrase-pinyin-data`](https://github.com/mozillazg/phrase-pinyin-data) | 多音词组注音校验与长尾词条拼音补充 | **MIT** |
| [Unicode `Unihan` & `Emoji 16.0` & `CLDR`](https://www.unicode.org/) | 全量汉字多音读音、Emoji 16.0 分组肤色与 CLDR 中文 Emoji 关键词 | **Unicode License v3** |
| [`BYVoid/OpenCC`](https://github.com/BYVoid/OpenCC) | `s2tw` 简体至繁体中文转换规则表 | **Apache-2.0** |

---

## 路线图与已知局限

### 项目路线图
- [x] **Phase 0–2 · 算法与基座验证**：完成本地 CLI 沙盘、80M 预算内的 12.6M / 26M 模型从零预训练与 INT8 量化导出。
- [x] **Phase 3 · Android 端侧客户端（`v2.4.0`）**：完成仿 Gboard 5 行布局与长句无省略候选条、模糊音/简拼/全简混拼/半截拼音渐进补全/QWERTY 邻键容错、单字组词与个人二元组连续联想、小窗自动悬浮与比例缩放、Unicode 16.0 全量 Emoji 与离线中文拼音联想、**双层 15 万 L1 + 188 万 L2 聚簇索引模糊音 SQLite 离线词库**、全量 `Unihan` 多音字、**仿 Gboard 一/二级符号键盘与 `Ω` 分类 Unicode 符号页**、离线 `.onnx`/`.db`/`.tsv` 导入与选词命中统计诊断导出。
- [ ] **Phase 4 · macOS 桌面客户端**：基于 `InputMethodKit` 构建，直接复用同一套 12.6M ONNX 模型、全拼/二元组词库与个人 `.tsv` 词表。
- [ ] **Phase 5 · 离线优先多端异步同步**：设计端对端加密（E2EE）的 CRDT OpLog + 混合逻辑时钟（HLC）同步协议，在弱网下异步合并手机与电脑端的个人词频记忆。
- [ ] **Phase 6 · Windows 桌面客户端**：基于 TSF（Text Services Framework）实现相同词库与推理引擎接入。

### 已知局限（客观说明）
1. **冷启动与首次扩展库解压**：Android 端激活服务载入 L1 词库、Bigram 与 ONNX 会话约需 **2–3 秒**；内置 V3 百万扩展库后，**仅首次升级启动**会在后台静默解压一次 `ext_lexicon_v3.db`（约 `88.46 MB` 磁盘空间），解压期间先由 15 万 L1 热词即时响应，完成后自动挂载不再重复。
2. **小窗识别的系统差异**：小窗自动切换悬浮依赖系统提供的自由窗口属性及应用回传的 `CursorAnchorInfo` 缩放矩阵；不同品牌/版本系统的实现存在差异，如遇个别小窗场景未自动触发，可导出或分享设置页中的 `.md` 诊断日志（`WinDetect` 记录）进行规则适配。
3. **可选联网补全的边界**：联网生僻词联想依赖第三方公开接口与网络通畅性；离线环境下会自动静音降级为纯本地解码与单字拼词。

如需查看各版本功能演进请参阅 [更新日志 (CHANGELOG.md)](CHANGELOG.md)；如需查看端侧量化选型依据与多端 CRDT 同步方案设计，请参阅 [PROJECT_DESIGN.md](PROJECT_DESIGN.md)。
