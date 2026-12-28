# Boo-board 端侧小模型输入法工作区指南

本工作区面向 **0 基础编程者**，采用“**Android 微信高频聊天优先 → macOS → Windows**”以及“**全拼简体自研小模型 + OpenCC 繁体 + 开源英文词库**”的三语融合方案。

## 目录结构

- [PROJECT_DESIGN.md](file:///Users/alex/Desktop/dick%20board/PROJECT_DESIGN.md)：完整项目架构、80–100 MB 体积预算、训练与避坑指南（v1.1）。
- [eval/benchmark_seed.jsonl](file:///Users/alex/Desktop/dick%20board/eval/benchmark_seed.jsonl)：首批 30 条评测黄金样本（涵盖微信口语、长句、简拼、中英混排、繁体校验与基础英文）。
- [prototype/tiny_ime_cli.py](file:///Users/alex/Desktop/dick%20board/prototype/tiny_ime_cli.py)：Phase 0 零依赖 Python 命令行输入法沙盘与自动评测脚本。
- [colab/01_tinyime_model_probe_and_setup.ipynb](file:///Users/alex/Desktop/dick%20board/colab/01_tinyime_model_probe_and_setup.ipynb)：Google Colab 第 1 号笔记本（挂载 Google Drive、验证 30M 模型参数与 INT8 体积、断点保存测试）。
- [colab/02_phase1_data_vocab_and_ngram.ipynb](file:///Users/alex/Desktop/dick%20board/colab/02_phase1_data_vocab_and_ngram.ipynb)：Google Colab 第 2 号笔记本（Phase 1：清洗微信风格混合语料、构建 8192 定制字表与训练分片、生成全拼词库 + Bigram 基线与基础英文词典）。
- [colab/03_phase2_train_and_quantize_slm.ipynb](file:///Users/alex/Desktop/dick%20board/colab/03_phase2_train_and_quantize_slm.ipynb)：Google Colab 第 3 号笔记本（Phase 2：V1 试训 26M 模型、导出 INT8 量化 ONNX 并做重排前后同台对比）。
- [colab/04_v2_data_scale_and_lexicon.ipynb](file:///Users/alex/Desktop/dick%20board/colab/04_v2_data_scale_and_lexicon.ipynb)：Google Colab 第 4 号笔记本（V2 主力数据：8,000 万字 60% 口语强化语料、修复单字虚高与多音字覆盖、25 万词库与 60 万 Bigram）。
- [colab/05_v2_train_and_eval_slm.ipynb](file:///Users/alex/Desktop/dick%20board/colab/05_v2_train_and_eval_slm.ipynb)：Google Colab 第 5 号笔记本（V2 主力训练：8,000 步精训 26M 模型、修复 ORT 线程抖动、20 句微信盲测考卷 + `s2tw` 繁体）。
- [colab/06_v2_cpu_eval_only.ipynb](file:///Users/alex/Desktop/dick%20board/colab/06_v2_cpu_eval_only.ipynb)：Google Colab 第 6 号笔记本（0 GPU 低内存纯 CPU 独立验收：直接读取 Drive V2 成品做 Top-6 限批重排盲测）。
- [colab/07_v2_fast12m_and_clean_lexicon.ipynb](file:///Users/alex/Desktop/dick%20board/colab/07_v2_fast12m_and_clean_lexicon.ipynb)：Google Colab 第 7 号笔记本（词库净化修复 + 训练 12.6M 极速模型 + 26M vs 12.6M 三方 A/B 盲测）。
- [colab/08_pack_android_assets.ipynb](file:///Users/alex/Desktop/dick%20board/colab/08_pack_android_assets.ipynb)：Google Colab 第 8 号笔记本（打包 `tinyime_assets_v2.zip` 离线模型与 OpenCC 词表包）。
- [android/](file:///Users/alex/Desktop/dick%20board/android)：Android 仿 Gboard 26 键端侧输入法工程（Kotlin 核心 + ONNX Runtime 12.6M + OpenCC 繁简 + L1 个人词库）。
- [.github/workflows/build-android-apk.yml](file:///Users/alex/Desktop/dick%20board/.github/workflows/build-android-apk.yml)：GitHub Actions 云端自动编译打包 `.apk` 流水线。

---

## 第 1 步：在 Mac 终端跑通本地沙盘评测

打开终端，运行以下命令自动评测 30 条种子样本：

```bash
python3 "/Users/alex/Desktop/dick board/prototype/tiny_ime_cli.py" --eval
```

启动交互式命令行打字体验（支持 `:trad` 切繁体、`:hans` 切简体、`:en` 切英文、`:learn 拼音 词条` 教它新词）：

```bash
python3 "/Users/alex/Desktop/dick board/prototype/tiny_ime_cli.py"
```

---

## 第 2 步：在 Google Colab 上完成算力摸底

1. 打开浏览器进入 [Google Colab](https://colab.research.google.com/)，上传 `colab/01_tinyime_model_probe_and_setup.ipynb`。
2. 首次测试建议在菜单选 **免费 T4 或 CPU**，依次点击每格左侧 ▶ 运行，确认能自动在你的 Google Drive 创建 `TinyIME` 文件夹并跑通 30M 模型体积核算（INT8 约 ~29.7 MB）。
3. 确认环境顺畅后，上传 `colab/02_phase1_data_vocab_and_ngram.ipynb`，在菜单把运行时切换为 **CPU + 高 RAM**（不需要 GPU），点击 **全部运行** 生成清洗语料、8192 词表、训练分片与统计 N-gram 基线。
4. 完成后上传 `colab/03_phase2_train_and_quantize_slm.ipynb`，把运行时切换为 **L4 GPU**（或 **T4 GPU**），点击 **全部运行** 训练 26M 模型并导出 `tinyime_26m_int8.onnx` 与查看神经重排效果。
5. **V2 主力模型强化（当前阶段）**：
   - 上传 `colab/04_v2_data_scale_and_lexicon.ipynb`，选 **CPU + 高 RAM** 跑出 8,000 万字 V2 语料与升级词库（存至 `TinyIME/v2/`）。
   - 上传 `colab/05_v2_train_and_eval_slm.ipynb`，选 **L4 GPU** 或 **A100 GPU** 跑 8,000 步精训并验证 20 句微信实战考卷。
   - 若只想快速验证已保存的 V2 成品，直接上传 `colab/06_v2_cpu_eval_only.ipynb` 并选普通免费 **CPU**，即可在 1 分钟内输出 `val_loss`、20 句考卷与真实内存占用。
   - 如需同步对比极速版与修复后词库：上传 `colab/07_v2_fast12m_and_clean_lexicon.ipynb`，选 **L4 GPU** 或 **A100 GPU**，一键净化词库、训练 12.6M 极速模型并跑完 26M vs 12.6M 三方客观 A/B 对比。

---

## 第 3 步：打包 V2 资产并云端编译 Android 仿 Gboard APK

1. **在 Colab 打包离线资产包**：上传 `colab/08_pack_android_assets.ipynb`（选免费 **CPU** 运行约 15 秒），从你的 Google Drive 下载生成的 `TinyIME/v2/exports/tinyime_assets_v2.zip`（约 24 MB）。
2. **上传代码并发布资产到 GitHub**（支持 Public 或 Private 仓库）：
   - 在 GitHub 新建一个空仓库 `TinyIME`，将本目录已提交好的 `main` 分支推送到 `https://github.com/Alexlooking/TinyIME.git`。
   - 在仓库右侧点击 **Releases -> Create a new release**（标签可填 `v2-assets`），把 `tinyime_assets_v2.zip` 上传为附件并发布（**无需配置任何仓库变量**）。
3. **触发云端编译**：
   - 打开仓库 **Actions** 页面，选中 `Build TinyIME Android APK`，点 **Run workflow**（流水线会自动从你刚发布的 Release 拉取 `tinyime_assets_v2.zip` 并编入 APK）。
4. **手机安装使用**：等待约 2–4 分钟编译绿勾后，点进该次运行记录底部 **Artifacts -> `TinyIME-v2-android-apk`** 下载解压出 `app-debug.apk` 传到 Android 手机安装；打开 App 按界面提示完成 2 步启用，即可在微信试用！
