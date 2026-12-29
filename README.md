<div align="center">

<img src="android/app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png" width="96" height="96" alt="Boo-board Logo" />

# Boo-board

**面向端侧离线运行的 12.6M 超小参数个性化输入法（Android 优先 · 简/繁/英融合 · 仿 Gboard 交互）**

[![Android APK CI](https://github.com/Alexlooking/Boo-board/actions/workflows/build-android-apk.yml/badge.svg)](https://github.com/Alexlooking/Boo-board/actions/workflows/build-android-apk.yml)
![Version](https://img.shields.io/badge/Version-v0.5.6--booboard-5C97F5?style=flat-square)
![Platform](https://img.shields.io/badge/Android-API%2026%2B-3DDC84?style=flat-square)
![Model](https://img.shields.io/badge/Model-12.6M%20INT8%20ONNX-FF6F00?style=flat-square)
![Emoji](https://img.shields.io/badge/Emoji-Unicode%2016.0-FBBC04?style=flat-square)

[项目简介](#项目简介) · [核心特色](#核心特色) · [架构与体积](#系统架构与资产体积) · [实测数据](#实测数据) · [安装指引](#安装与使用指引) · [训练与个性化](#从零训练与私有个性化流水线) · [路线图与局限](#路线图与已知局限)

</div>

---

## 项目简介

**Boo-board** 是一个从零训练超小参数语言模型、主打**端侧完全离线低延迟推理**与**个人用语习惯自适应**的输入法项目。整个端侧资源包预算控制在 **80–100 MB** 上限内（当前 V2 离线资产包压缩后约 **25.1 MB**，核心模型仅 **15.61 MB**），当前已完成并持续迭代 **Android 客户端（`v0.5.6-booboard`）**，后续将向 macOS 与 Windows 扩展。

与依赖云端重度大模型预测或固定静态词库的常规方案不同，Boo-board 采用**「本地统计召回 + 端侧 12.6M 神经网络异步重排 + 本地私有词频自学习」**架构：保证每次敲击微秒级响应，同时让个人高频词、群聊梗与固定搭配离线留存在用户自己设备中。

---

## 核心特色

### 1. 端侧双阶段低延迟解码引擎
- **毫秒级首拍召回**：内置净化后的 24.4 万+ 中文词库与 15 万二元组（Bigram）统计基线，叠加本地 SQLite L1 个人习惯词库完成快速召回，实机首拍召回平均 **1.90 ms**。
- **异步神经重排（不卡按键）**：输入长度 `≥ 4` 字符时，在 **85 ms 防抖窗口**后由后台单线程调用从零预训练并量化导出的 **12.6M INT8 ONNX Transformer**（`6L / d_model=384 / 6H / 2KV GQA / SwiGLU / RoPE / Tied Embedding`，`vocab=8192`）进行 `160 ms` 预算内的异步重排；触控响应与主线程渲染完全不受推理波动影响。

### 2. 三语融合与容错输入
- **全拼 + 模糊音 + 首字母简拼**：内置常见声韵母模糊音（`z/zh`、`c/ch`、`s/sh`、前后鼻音）及可选扩展模糊音（`l↔n`、`f↔h`、`r↔l`），支持首字母简拼与错字容错。
- **生僻字单字逐段组词与自动记忆**：展开面板支持**「仅单字」**过滤，对冷门字或自造梗可逐字点选上屏；连续完整输入后自动记入本地 L1 个人词库，并在 2 秒内回删时自动降权惩罚误上屏词条。
- **简体 / 繁体 / 基础英文切换**：简体主力自研模型搭配按需加载的 **OpenCC `s2tw`（156,717 条繁简转换规则）** 及 **57,294 词开源英文词典**，支持工具栏一键切换 `简 / 繁` 与 `中 / En`。

### 3. 仿 Gboard 多形态键盘与完整 Emoji
- **暗/亮色自适应 5 行 Gboard 样式**：对齐日常打字比例的数字顶栏、上滑输入标点、空格键左右滑动移动光标、全宽扁平候选栏与顶部浮动拼音标签。
- **多形态自适应布局**：支持自由高度调节（`220–360 dp`）、左右单手模式，以及 `v0.5.5` 新增的**小窗模式自动识别与悬浮切换**（检测 HyperOS/Android 自由小窗自动进入 `18dp` 圆角悬浮卡片；离开小窗后自动恢复常规停靠模式），并支持底部 `⤡` 手柄与设置滑块进行 **`72%–138%` 锁比例拖拽缩放**与横竖屏独立坐标记忆。
- **剪贴板与完整 Unicode 16.0 Emoji**：内置支持置顶与一键清空非置顶项的剪贴板卡片；Emoji 面板直接集成官方 **Unicode Emoji 16.0** 全量数据（最近使用 + 9 个标准分组共 **10 个分类 Tab**、**1,906 个基础 Emoji**、**323 个**带 5 档单一肤色长按选择项），支持随键盘宽度自适应调整列数（`6–14` 列）。

### 4. 严格隐私边界与私有微调
- **本地私有离线导入/导出**：支持在 App 内直接离线导入个人聊天语料微调出的 `.onnx` / 词表包（`.zip` 或 `.tsv`），以及一键将本机累积的个人习惯词库导出为 `.tsv` 备份，覆盖升级或更换设备不丢失词频记忆。
- **敏感输入框自动无痕**：遇到系统密码框或敏感输入类型时，自动切换为 **`🔒 无痕`** 状态，强制关闭个人词频写入、神经上下文缓存与联网搜词。
- **节制且脱敏的联网补全（可选开关）**：在开启「自动联网搜词」且非密码框时，仅将纯小写 ASCII 拼音发送至公开拼音建议源，对长拼音严格过滤单字噪声并将单次云端补全严格限制在 **1–2 条全匹配候选**，不淹没本地与个人词库。

---

## 系统架构与资产体积

```mermaid
flowchart LR
    A["拼音 / 模糊音 / 简拼输入"] --> B["首拍召回：词库 · Bigram · L1 个人库"]
    B -->|"首拍约 1–7 ms 直接上栏"| C["候选栏与展开网格"]
    B -->|"长度 ≥ 4，85 ms 防抖"| D["12.6M INT8 ONNX 异步重排"]
    B -.->|"可选：仅纯 ASCII 拼音"| E["联网生僻词补全（限 1–2 条）"]
    D --> C
    E --> C
    C --> F["OpenCC s2tw 按需繁简转换"]
    F --> G["上屏提交 & L1 自学习 / 2s 回删惩罚"]
```

### 端侧离线资产明细

| 资源文件 | 作用说明 | 大小 / 规模 |
|---|---|---|
| `tinyime_fast12m_int8.onnx` | 从零训练的 12.6M 端侧 INT8 神经重排模型 | `15.61 MB`（6L / d=384 / 8192 词表） |
| `lexicon_zh_clean.tsv.gzbin` | 清洗净化后的简体全拼基础词库（按需解压读取） | `2.54 MB`（250,058 条，实机载入 244,250 词） |
| `bigram_zh.tsv.gzbin` | 二元统计语言模型首拍召回表 | `5.53 MB`（端侧载入 150,000 条二元组） |
| `lexicon_en.tsv.gzbin` | 基础英文词典（用于 `En / 中` 英文输入） | `0.25 MB`（57,294 词） |
| `opencc_s2tw.tsv.gzbin` | 简转繁映射表（切换繁体时懒加载） | `156,717` 条规则 |
| `vocab_8192.json` | 端侧神经网络字符词表（语料覆盖率 100%） | `8,192` tokens |
| `unicode_emoji.tsv` | 官方 Unicode Emoji 16.0 数据集（仓内内置） | `51.5 KB`（9 组 / 1,906 基础 / 323 肤色） |

> 离线资产压缩包 `tinyime_assets_v2.zip` 合计约 **25.1 MB**（含词库与模型），实际解压后资产总占约 ~38 MB，远低于 **80–100 MB** 的预设上限；若导入个人微信微调模型（同样为 `15.61 MB`），仅原地替换端侧推理权重，不叠加翻倍体积。

---

## 实测数据

### 1. 通用 20 句日常口语盲测（Google Colab CPU · Top-4 重排 A/B 对比）

| 方案 | 模型体积 | Top-1 准确率 | Top-3 准确率 | 单句重排耗时（平均 / P95） |
|---|---|---|---|---|
| 纯统计基线（Lexicon + Bigram） | `—` | `50% (10/20)` | `—` | `2.31 ms` / `3.50 ms` |
| V2 26M INT8 ONNX | `29.82 MB` | `80% (16/20)` | `95% (19/20)` | `10.5 ms` / `13.4 ms` |
| **V2 12.6M 极速版（当前主力）** | **`15.61 MB`** | **`90% (18/20)`** | **`95% (19/20)`** | **`7.2 ms`** / **`9.5 ms`** |

### 2. 私有微信语料微调对比（12.6M 模型 · 40 句留出集纯神经网络重排）

> 以下对比在 **未注入个人高频词库** 的条件下进行，仅测试神经重排器在个人 51.6 万条真实对话留出集上的语言风格迁移效果：

| 评测维度 | V2 通用基座（微调前） | 私有微调 1200 步后（`booboard_personal_12m_int8.onnx`） |
|---|---|---|
| 个人验证集困惑度（PPL ↓） | `179.57` | **`39.49`** |
| 个人微信 40 句留出集 Top-1 | `25% (10/40)` | **`45% (18/40)`**（Top-3→Top-1 转化率 `18/19 = 94.7%`） |
| 个人微信 40 句留出集 Top-3 | `42.5% (17/40)` | `47.5% (19/40)` |
| 通用 20 句回归集 Top-1（防遗忘验证） | `15/20` | **`16/20`**（Top-3 维持 `16/20`） |

> 注：神经重排受限于第一阶段通用召回池。配合本地无监督脚本从个人语料再挖掘 **4,500 条**专属口癖/词组导入 L1 个人词库后，可补足私有新词的首拍召回缺口。

### 3. Android 真机诊断参考（Xiaomi `SDK 37 · arm64-v8a`）
- **首拍统计召回**：平均 **`1.90 ms`**（P95 **`7.14 ms`**）
- **12.6M ONNX 神经重排**：平均 **`35.2 ms`**（P95 **`44.6 ms`**，超时 `0`）
- **触控响应峰值**：`11.26 ms`
- **引擎冷启动初始化**：约 **`3.3 s`**（一次性加载词库与 ONNX 会话，初始化后常驻复用）

---

## 安装与使用指引

### 方式一：直接安装 GitHub Actions 编译好的 APK（最快捷）

1. 打开本仓库的 [Build Boo-board Android APK](https://github.com/Alexlooking/Boo-board/actions/workflows/build-android-apk.yml) 工作流页面，点击最近一条绿色（`Success`）构建记录。
2. 滑动到页面底部的 **Artifacts**，下载 `Boo-board-v0.5.6-*` 压缩包并解压出 `.apk` 文件。
3. 将 `.apk` 发送到 Android 手机（要求 **Android 8.0 / API 26+**，支持 `arm64-v8a` 与 `armeabi-v7a`）完成安装。
4. 打开手机桌面上的 **Boo-board** 图标，依次点击：
   - **第 1 步：在系统设置中勾选启用 Boo-board**
   - **第 2 步：将默认输入法切换为 Boo-board**
   即可在微信等任意输入框中使用。

### 方式二：Fork 仓库并在云端自行构建（无需本地 Android Studio）

本项目的 [GitHub Actions 工作流](.github/workflows/build-android-apk.yml) 会在云端自动完成资产注入、PKCS12 签名与 APK 打包：

1. **准备模型资产 Release**：
   - 将训练与打包脚本生成的 `tinyime_assets_v2.zip`（可通过 [08_pack_android_assets.ipynb](colab/08_pack_android_assets.ipynb) 生成，或参考上游 Release 资产）上传到你 Fork 仓库的任意一个 GitHub **Release** 中；或者在仓库 **Settings -> Variables** 添加变量 `TINYIME_ASSETS_URL` 指向该 zip 直链。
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

## 从零训练与私有个性化流水线

如果你希望从零复现语言模型训练、词表构建，或用自己的聊天记录做私有微调，仓库内已提供完整 Google Colab 笔记本与本地无依赖脚本：

### Google Colab 云端训练链（按序号顺序执行）

| 阶段 | Notebook | 推荐运行时 | 核心职责 |
|---|---|---|---|
| 环境摸底 | [01_tinyime_model_probe_and_setup.ipynb](colab/01_tinyime_model_probe_and_setup.ipynb) | CPU / 免费 T4 | 挂载 Google Drive，验证参数量、INT8 体积与断点续训读写 |
| Phase 1 数据 | [02_phase1_data_vocab_and_ngram.ipynb](colab/02_phase1_data_vocab_and_ngram.ipynb) | CPU + 高 RAM | 清洗混合语料、构建 8192 字表、导出 V1 Bigram 与英文词表 |
| Phase 2 试训 | [03_phase2_train_and_quantize_slm.ipynb](colab/03_phase2_train_and_quantize_slm.ipynb) | T4 / L4 GPU | 从零试训 26M V1 模型并导出动态量化 INT8 ONNX |
| V2 语料升级 | [04_v2_data_scale_and_lexicon.ipynb](colab/04_v2_data_scale_and_lexicon.ipynb) | CPU + 高 RAM | 增强口语配比与多音字覆盖，构建 25 万词库与升级 Bigram |
| V2 26M 精训 | [05_v2_train_and_eval_slm.ipynb](colab/05_v2_train_and_eval_slm.ipynb) | L4 / A100 GPU | 8,000 步训练 26M 模型并输出 20 句盲测与 `s2tw` 验证 |
| 纯 CPU 验收 | [06_v2_cpu_eval_only.ipynb](colab/06_v2_cpu_eval_only.ipynb) | 普通 CPU | 免 GPU 快速验收 V2 成品困惑度、考卷耗时与内存占用 |
| **12.6M 主力模型** | [07_v2_fast12m_and_clean_lexicon.ipynb](colab/07_v2_fast12m_and_clean_lexicon.ipynb) | **L4 / A100 GPU** | **净化词库并训练 12.6M 极速主力模型，输出三方 A/B 盲测** |
| 资产打包 | [08_pack_android_assets.ipynb](colab/08_pack_android_assets.ipynb) | 普通 CPU | 一键打包 Android 端所需的 `tinyime_assets_v2.zip` |
| **私有微调** | [09_personal_finetune_12m.ipynb](colab/09_personal_finetune_12m.ipynb) | **L4 GPU** | **以 70% 个人语料 + 30% 通用回放微调 12.6M 并导出 `.zip`** |

### 本地 Python 脚本与 CLI 沙盘（均使用 Python 标准库）

| 脚本 | 作用 | 使用示例 |
|---|---|---|
| [tiny_ime_cli.py](prototype/tiny_ime_cli.py) | 零依赖终端输入法沙盘与 30 条黄金用例评测 | `python3 prototype/tiny_ime_cli.py --eval` |
| [extract_wechat_personal.py](scripts/extract_wechat_personal.py) | 微信导出 Markdown 脱敏清洗并切分留出集 | `python3 scripts/extract_wechat_personal.py --help` |
| [mine_wechat_slang.py](scripts/mine_wechat_slang.py) | 基于 PMI + 左右邻熵无监督挖掘群聊热梗（macOS 原生转换拼音） | `python3 scripts/mine_wechat_slang.py --help` |
| [build_unicode_emoji_asset.py](scripts/build_unicode_emoji_asset.py) | 从官方 Unicode `emoji-test.txt` 生成轻量化 TSV | `python3 scripts/build_unicode_emoji_asset.py <emoji-test.txt> <out.tsv>` |

> 隐私约定：所有私有原始聊天语料（`local_private_wechat/`）与本地签名密钥（`local_signing/`、`*.p12`、`*.jks`）以及超大二进制权重文件（`*.onnx`、`*.pt`、`*.gzbin`）均已在 [.gitignore](.gitignore) 中强制忽略，禁止入库。

---

## 仓库目录结构

```text
Boo-board/
├── .github/workflows/
│   └── build-android-apk.yml          # 云端自动拉取 V2 资产、签名并构建 APK
├── android/
│   └── app/
│       ├── build.gradle.kts           # Android 构建配置（API 26–34，ONNX Runtime 1.20.0）
│       └── src/main/
│           ├── assets/emoji/
│           │   └── unicode_emoji.tsv  # 官方 Unicode 16.0 Emoji 数据集（51.5 KB）
│           ├── java/com/tinyime/android/
│           │   ├── TinyImeService.kt  # InputMethodService 主控与前后台解码调度
│           │   ├── SmallWindowDetector.kt  # 小窗/自由窗口多信号识别器
│           │   ├── InputHostHelper.kt # 密码框检测与窗口 Insets 裁切
│           │   ├── SettingsActivity.kt     # 引导、参数开关、离线包导入/导出与诊断
│           │   ├── engine/            # ImeEngine · PinyinDecoder · ONNX · OpenCC · Cloud · SQLite
│           │   └── ui/                # 仿 Gboard 自绘键盘 · 悬浮缩放 · 剪贴板 · Emoji 面板
│           └── res/                   # 暗/亮双色主题、全套布局与 Bangboo 自适应图标
├── colab/                             # 01–09 从零预训练、A/B 评测与私有微调 Notebooks
├── eval/
│   └── benchmark_seed.jsonl           # 30 条中文口语/简拼/繁简/英文基础评测集
├── prototype/
│   └── tiny_ime_cli.py                # Phase 0 本地命令行输入法沙盘
├── scripts/                           # 本地个人热词挖掘、语料脱敏与 Emoji 构建脚本
├── PROJECT_DESIGN.md                  # 完整项目规划书与端侧架构设计文档
└── README.md
```

---

## 路线图与已知局限

### 项目路线图
- [x] **Phase 0–2 · 算法与基座验证**：完成本地 CLI 沙盘、80M 预算内的 12.6M / 26M 模型从零预训练与 INT8 量化导出。
- [x] **Phase 3 · Android 端侧客户端（`v0.5.6-booboard`）**：完成仿 Gboard 5 行布局、模糊音/简拼、单字组词记忆、小窗自动悬浮与比例缩放、Unicode 16.0 全量 Emoji、离线私有微调包导入与 `.tsv` 备份、Markdown 诊断报告导出与固定签名 CI。
- [ ] **Phase 4 · macOS 桌面客户端**：基于 `InputMethodKit` 构建，直接复用同一套 12.6M ONNX 模型、全拼/二元组词库与个人 `.tsv` 词表。
- [ ] **Phase 5 · 离线优先多端异步同步**：设计端对端加密（E2EE）的 CRDT OpLog + 混合逻辑时钟（HLC）同步协议，在弱网下异步合并手机与电脑端的个人词频记忆。
- [ ] **Phase 6 · Windows 桌面客户端**：基于 TSF（Text Services Framework）实现相同词库与推理引擎接入。

### 已知局限（客观说明）
1. **冷启动初始化耗时**：Android 端首次激活服务载入全量词库、Bigram 与 ONNX 会话约需 **3.3 秒**，后续驻留后台无需重复加载。
2. **小窗识别的系统差异**：小窗自动切换悬浮依赖系统提供的自由窗口属性及应用回传的 `CursorAnchorInfo` 缩放矩阵；不同品牌/版本系统的实现存在差异，如遇个别小窗场景未自动触发，可复制设置页中的诊断日志（`WinDetect` 记录）进行规则适配。
3. **可选联网补全的边界**：联网生僻词联想依赖第三方公开接口与网络通畅性；离线环境下会自动静音降级为纯本地解码与单字拼词。

如需查看更完整的端侧量化选型依据与多端 CRDT 同步方案设计，请参阅 [PROJECT_DESIGN.md](PROJECT_DESIGN.md)。
