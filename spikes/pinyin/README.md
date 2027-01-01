# 独立中文输入引擎实验

[设计与接入](DESIGN.md)。Linux 主机实验，解码器没有链接 Rime。无需模型时只依赖 C++20 和 OpenSSL 开发包。Python 3.10+ 负责词库和离线评测。可选重排另需 numpy、onnxruntime。Android 实验包构建与真机测试见下文。

Android 随包引擎支持全拼、简拼混拼、九宫格、四种双拼、笔画和小鹤音形。音形直接使用导入的规范化码表。选择 Feelime 时导入音形无需 Rime 编译，切回 Rime 时按需补编。全拼和九宫格可启用模糊音。拼音系列读取追加词条，按方案和实际输入键串独立记录选词。自研引擎的选词记录随用户词库备份和恢复，格式见[用户数据备份](../../docs/design/userdata.md)。1.8.0-dev 常规包同时包含两套引擎，默认选用 Feelime。M1 自然码回放见[验证说明](../../docs/testing/verification.md#m1-自然码回放)。两套引擎共用留档源表。Feelime 独立编译基础词库，切回 Rime 时才从缓存还原或编译相应文件。支持从 Rime 备份手动迁移内置拼音类键盘的学习记录。尚未支持任意第三方方案。下文命令行程序仅用于全拼评测。

## Android 拼音候选翻页

逐键解码时，每个读音组最多参与 32 条，每个位置保留 24 条不同的组合。首批结果快显示完时，再从覆盖当前输入的词库区间取出低频词。每组按词频降序存放，合并时同时扣除模糊音、简拼等代价。一次最多向 Kotlin 返回 32 条新结果，翻页过程中保留先前的顺序和选词标识。同一文字消耗不同按键数时允许分别选中。

翻页补充的是词库直接命中的字词。多词拼出的整句仍受搜索宽度限制。为控制极端歧义输入的耗时，翻页时完整读音、模糊读音、简拼的搜索上限分别为 16,384、4,096、4,096 次成功扩展。无法保证任意第三方词库下所有混拼路径都可达。

运行下文的 replay.sh 可核对内置词库中 shi 的 416 个词条在全拼、自然码和九键下的覆盖，另用独立导入的 103 个同码词验证翻页顺序、学习、追加词去重和旧页点选。

## 复现

在本目录执行。先将 [frost 归档](https://codeload.github.com/gaboolic/rime-frost/tar.gz/96278d8) 放在自己的实验目录下，命名为 frost.tgz。SHA-256 与 scripts/research/fetch-native-engine-inputs.sh 一致。请使用专用空目录，不覆盖其他文件。

```bash
d=~/tmp/feelime-engine
mkdir -p "$d"
echo "ee4d2438bef22896dbad1d1027970370c53e3ffee3dd82a03f6615838036efbb  $d/frost.tgz" | sha256sum -c -
tar xzf "$d/frost.tgz" -C "$d" --wildcards '*/cn_dicts/*.dict.yaml'
python3 ../../libfeelime/tools/build.py "$d/rime-frost-96278d8/cn_dicts" > "$d/lex.tsv"
make && make test
printf "xian\nxi'an\nnih\nnihao\nnihao<\n" | ./pinyin "$d/lex.tsv"
python3 evaluate.py ../../scripts/research/dict-ab/cases.tsv "$d/lex.tsv"
```

每行独立会话，接受小写 a-z，ü 输入 v。单引号强制音节边界，左尖括号退格。输出按 tab 分隔，依次为已覆盖字母数、待处理字母、首选是否单条词典命中、最多 24 项分数与文字。空输入无候选，非法键、开头或连续分隔符、空退格、超过 256 个字母均令进程报错退出。只读取本地编译器产生的可信 TSV，暂不支持导入任意 YAML。

[下载 Nova 公开集](https://github.com/nova-ime/nova-eval/blob/main/data/nova-eval.tsv) 命名为 nova.tsv。
从 [CyIME 模型仓库](https://www.modelscope.cn/models/Cyletix/cyime-model/files) 取得 t9_ngram-v10e-17m-v3.c3.lm、t9_rerank-rs1-dr5.onnx、t9_rerank-v1.vocab，保持原名放在同一实验目录。程序校验这三个文件的摘要。该仓库模型卡标记 Apache License 2.0，未详列训练来源。frost 按项目现有记录为 GPL-3.0。常规包使用由 frost 和项目补充词条生成的 FPY1 词库。Nova、三元模型和神经重排模型均不随包分发。

```bash
echo "29a7859b5b6ac4c95cb4eca065a87d9398499b90696a297fba11c72e0f61566b  $d/nova.tsv" | sha256sum -c -
lm="$d/t9_ngram-v10e-17m-v3.c3.lm"
./test "$lm"
for f in ../../scripts/research/dict-ab/cases.tsv "$d/nova.tsv"; do
    python3 evaluate.py "$f" "$d/lex.tsv"
    python3 evaluate.py "$f" "$d/lex.tsv" --lm "$lm"
    python3 evaluate.py "$f" "$d/lex.tsv" --lm "$lm" --neural "$d"
    python3 evaluate.py "$f" "$d/lex.tsv" --neural "$d"
    python3 evaluate.py "$f" "$d/lex.tsv" --neural "$d" --protect-word
done
```

在含 nova.tsv 的实验目录运行 `bash <本目录绝对路径>/compare-rime.sh` 复跑 Rime 基线。脚本沿用 [dict-ab](../../scripts/research/dict-ab/README.md) 的 probe_eval.c。Linux librime 1.10，shared 取当前仓库 luna_pinyin 的 schema.yaml、table.bin、prism.bin、reverse.bin，另放 rime-compile/default.yaml 和系统 /usr/share/opencc 目录。每组独立空用户目录。Nova 转为两列，第一列用 pinyin 去空格，第二列为 sentence。两边的 frost 来源相同，编译、简繁转换和权重处理有差异。#144 扩展重排来自另一个研究工作区，依赖其额外脚本，本目录不包含该对照实现。

## 实测

基线提交 4984792。短测含短语和句子，允许竖线分隔的多个答案。Nova 涵盖四个 split，逐句独立，逐键追加，不提供上文或分词提示。只在末键精确匹配，残留字母计错。

| 配置 | 短测首选 /172 | Nova 首选 /5736 | 前三 | 前24 |
|---|---:|---:|---:|---:|
| Rime | 164 | 2473 (43.11%) | 2473 | 未测 |
| Rime 扩展重排 #144，分差 6 | 未测 | 2907 (50.68%) | 未测 | 未测 |
| 词频 | 164 | 2606 (45.43%) | 3519 | 4492 |
| 三元 | 158 | 2352 (41.00%) | 3132 | 4064 |
| 三元 + 重排 | 156 | 2839 (49.49%) | 3581 | 4064 |
| 词频 + 重排 | 159 | 3090 (53.87%) | 3896 | 4492 |
| 词频 + 重排，保护整词 | 164 | 3090 (53.87%) | 3896 | 4492 |

建议后续以最后一行为基线。保护整词后短测有 12 条重排，改对 1 条、改错 1 条。Nova 重排 5456 条，改对 777 条、改错 293 条，232 条超预算。前 24 缺失答案的 1244 句仍需拆解。三元路径会跳过未收录的多音节词，分数和可搜索词表都发生变化，不能由此推断三元模型本身无效。

本机一次保护整词运行，184820 键，C++ 词库加载约 191 ms，追加 P50/P95 约 16/42 微秒，进程峰值 RSS 42364 KiB（含计时数组）。Python 单线程 ONNX 重排 P95 约 6.37 ms。两段单独计时，不含 IPC 和渲染，内存也不含 Python 重排。Nova 曾用于 #144 探索，本轮又据短测增加整词保护，存在选择偏差和训练集重叠可能，以上均非盲测或手机指标。

### 漏召回拆分

运行 `python3 diagnose.py "$d/nova.tsv" "$d/lex.tsv"`。仅用于无撇号、纯词频评测。先独立运行解码器，再对漏掉的答案做离线可达性检查。按目标文字位置和原始按键位置做动态规划，允许所有与两者同时匹配的词条，不读标注音节边界。先限制同码同切分前 32 项，再放开上限。该分析使用标准答案，绝不参与解码和选参。

Nova 1244 个前 24 未命中中，1208 个在现有限额下有合法路径，但在中途或最后被剪掉，36 个需要放开同音词上限，0 个完全无法拼出。短测的 3 个未命中均没有完全匹配路径。可达只证明能逐字或组词拼出，不保证包含整词或模型能排对。下一次实验优先测在固定延迟下如何让正确路径更早获得上下文分数，单纯扩大词库无法直接解决这些搜索损失。

### 复审后的对照

另用临时构建将 search.h 每列上限由 24 改为 64，按相同纯词频方法统计前 1、24、64 项。Nova 分别命中 2606、4492、4758（82.95%），逐键 P95 约 91 微秒。前两项总数不变，保留 24。若只给重排提供 24 条，扩大中间列的收益有限。

整词保护的判定单位是获胜路径，含单字。若相同文字的拆词路径得分更高，保留该路径并允许重排。未实现按表面文字反查所有切分后保护。三元模型沿用固定格式中的 40 位词哈希指纹，无法逐字核对碰撞，模型外多音节词、结束标记和切分历史的影响仍需分别验证。对照脚本缺失 RESULT 时直接失败，避免误用不完整结果。

## Android 构建与复现

常规构建使用仓库中的 arm64 动态库。Gradle 的 `:app:generatePinyinIndex` 任务用 Python 3 将 `scripts/data/luna_pinyin.table.txt` 和 `feelime-extra.dict.yaml` 离线编译为 `app/build/generated/feelimePinyin/assets/pinyin.fpy`。Rime 文本表对五个高频字的词频做了舍入，build.py 按原始白霜词典恢复精确值。生成结果需通过清单中的大小和 SHA-256 校验。输入和脚本不变时复用上次产物，清理构建目录后重新生成。不要把生成的索引提交到 Git。Gradle 可用 `-PfeelimePython=python` 或解释器完整路径覆盖默认的 `python3`。词频按 40 位十进制精度计算自然对数并舍入到六位小数，避免依赖宿主平台的数学库。索引大小和 SHA-256 统一以 third_party/manifest.json 为准。内置索引在打包前校验，调试覆盖目录同样需匹配。运行时仅按需映射内置索引，私有用户词库仍做完整校验。

下列步骤用于从上游原始词库重建索引、编译动态库并测试。词频解码与桌面共用 search.h，默认实验目录只含词频模型，可选神经重排见下节。需要 Linux、JDK 17 以上、已配置的项目构建环境和 Android NDK 28.0.13004108。沿用前文的实验目录，放置 frost.tgz 和 nova.tsv。以下从仓库根执行。

```bash
d=~/tmp/feelime-engine
bash libfeelime/tools/prepare-android.sh "$d"
export FEELIME_PINYIN_DIR="$d/android"
export FEELIME_APP_ID_SUFFIX=.dev7
./gradlew :app:compileDirectDebugKotlin -PfeelimeModels=thin
bash spikes/pinyin/replay.sh "$d"
```

宿主验证用当前构建的 Kotlin class、同源 JNI 的 Linux 版本、只读映射的实际 Android 词库运行。检查会话、第一页点选、翻页、部分选词、退格、光标、原串回车和分隔符，再把 5736 个去分隔全拼的首选与桌面逐条比对。这不能代替真机触控、安装包验证或 Android 性能测量。

FEELIME_PINYIN_DIR 仅在 debug 构建覆盖内置目录。变量要指向专用输出目录，不得混入其他资产。取消 FEELIME_PINYIN_DIR 即回到常规配置。使用独立的应用后缀避免占用其他会话的测试包。按项目设备规则先确认预览，再使用 scripts/install-debug-apk.sh 安装 thin 包。设置 → 键盘与输入 → 中文引擎，选择 Feelime 或 Rime，切换输入框后生效。

本轮宿主回放以实际编译的 Kotlin 适配器加载 Linux JNI，5736 条首选及消耗长度与桌面版一致。选择部分前缀后立即退格可取消选择，续打后退格先删新输入。Android arm64 thin 调试包已编译并核对未压缩词库摘要，默认构建不包含神经重排模型。更新原生实现或词典编译器时，只同步 android/jniLibs 到 app/src/feelime/jniLibs，核对上游重建的索引与 Gradle 生成的索引逐字节一致，并更新 third_party/manifest.json 的输入和产物摘要。

## 可选神经重排

从仓库根执行。使用上文已校验的模型及词表，prepare-android.sh 同时构建纯词频和重排两套资源。各自有独立目录，切换时只改 FEELIME_PINYIN_DIR。普通调试包及正式包均不需要下载该模型。

```bash
d=~/tmp/feelime-engine
bash libfeelime/tools/prepare-android.sh "$d" --neural
export FEELIME_PINYIN_DIR="$d/neural"
export FEELIME_APP_ID_SUFFIX=.dev7
./gradlew :app:assembleDirectDebug -PfeelimeModels=thin
```

独立主机测量还需 [ONNX Runtime Java 1.27.0](https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime/1.27.0/onnxruntime-1.27.0.jar)，放在实验目录，保持文件名。运行 `bash spikes/pinyin/neural/measure.sh "$d"`，脚本校验摘要，调用项目 Gradle 8.12 自带的 Kotlin 编译器。先用 Linux JNI 读取 Android FPY1 词库，核对完整首选，再用同一 Kotlin 重排器测 Nova。短测沿用桌面词频路径。保留整词首选，跳过不完整后缀。参数带 + 时保留预算内完整候选，去掉放不下的路径。无 + 则超限整句跳过。

| 共享前缀节点上限 | 短测首选 /172 | Nova 首选 /5736 | 实际推理句数 | 主机推理 P95 |
|---|---:|---:|---:|---:|
| 48+ | 165 | 3045 (53.09%) | 5645 | 1.38 ms |
| 72 | 165 | 2732 (47.63%) | 960 | 1.95 ms |
| 72+ | 164 | 3083 (53.75%) | 5684 | 2.14 ms |
| 288 | 164 | 3095 (53.96%) | 5456 | 6.95 ms |

表格记录 Linux JVM 的一次末键实验，未施加 Android 时间限制，不含模型加载或视图更新。与前文 Python 实验使用的推理运行时和数值实现不同，288 节点结果相差 5 句，原因未单独隔离。实验包暂选 48+，相对纯词频改对 693 句、改错 254 句，优先减少计算。这个选择使用了同一评测集，尚无独立盲测结论。

HostReplay 另用可控回调检查重排胜出、保留原首选、重复回调和关闭后迟到，以及部分选词后的候选池身份。没有模拟 Android 主线程调度。手机端仍需量化首屏延迟、超时率和资源释放，并专项检查隐私场景。

## Android 真机回归

在仓库根目录执行。先用上面的 thin 实验包，启用独立调试输入法。使用空闲设备，指定设备序列号 FEELIME_ADB_SERIAL 和对应的独立包名。测试会清空该包设置页的测试框，结束时恢复原系统输入法、实验包键盘和引擎偏好。

```bash
export FEELIME_PKG=com.feelime.ime.dev7
export PYTHONPATH="$PWD/scripts/verify"
flock -w 1800 "/tmp/feelime-gate-${FEELIME_ADB_SERIAL:?}.lock" \
  python3 -u scripts/verify/manual/device_pinyin_engine_verify.py
```

CPH2423 真机、内置键盘 3.76.25、启用神经模型的实验包通过以上专项。通过设置页切入自研引擎，触摸输入 nihao 后空格提交「你好」，点选「你」后显示「你hao」并刷新剩余候选，整句「我想去北京」上屏。把光标移到 niao 中间补 h 后回车提交 nihao。xi'an 首选「西安」，退格后保留 xi'a。切回 Rime 后预编辑恢复为 ni hao，空格提交「你好」。

另用键盘桥接接口整串输入作对照。zaihaijixufasheng 的纯词频首选为「在还继续发生」，实验包一次显示「灾害继续发生」。xiawuqugongyuan 多次仍显示「下午去公元」。实验包会在模型尚未就绪、忙碌或超时时保留词频结果。未逐次记录推理耗时，无法据此判断具体原因或推算真机准确率。

### 随包版本的验证范围

不设置 FEELIME_PINYIN_DIR，使用独立调试包和只读 Android 14 模拟器。设置 FEELIME_VERIFY_FRESH_PROFILE=1 后运行设备专项。已验证从 Rime 切到 Feelime、部分选词、分隔符退格、光标编辑、简拼混输、平翘舌、九键点选音节、笔画分段、四种双拼、重复选词与删除学习记录，最后切回 Rime 再次上屏。该模拟器报告物理键盘已连接，14 键草稿通过安装，选用被现有产品规则阻止，另用无物理键盘的真机验收。在另一份空白模拟器上通过系统文件选择器导入三份小型测试文件。基础词库在全拼、自然码和九键下均能上屏「霏灵霏」，恢复内置后 nihao 上屏「你好」。追加词条「霏灵试词」上屏后清空追加库。音形码表四码 abcd 唯一命中「霏灵」并自动上屏，清除后设置显示已移除。大型拼音词库测试见下文。

学习记录专项使用同样的独立调试包、设备锁和全新模拟器。用 `scripts/verify/ui-dump/build.sh` 构建测试 jar，推送到模拟器可读路径并通过 `FEELIME_UI_DUMP_JAR` 指定。运行 `PYTHONPATH=scripts/verify python3 scripts/verify/manual/device_pinyin_backup_verify.py`，主机 Python 需支持 sqlite3.deserialize。脚本通过系统文件选择器导出，取出学习记录后依次导入空数组、导出的记录和缺少该字段的旧格式，再核对进程内排序与 SQLite 内容。只在临时模拟器上运行，备份恢复会覆盖设置和用户数据。

为学习记录专项加 `--undo`，依次选择「天启」、再次选择后立即按退格、最后正常选择一次。退格后应只留下「天」，再次输入 tianqi 的首选仍为「天气」。核对三次操作后的数据库权重依次为 1024、1024、2048，最后首选升为「天启」。

在空白模拟器上安装 `scripts/verify/cursor-host/build.sh` 生成的测试应用，为学习记录专项加 `--privacy`。脚本先导入两条已知权重的记录，再依次进入普通框、声明禁止个性化学习的输入框和普通框。检查同一串 tianqi 的首选依次是「天启」「天气」「天启」，并核对受限框中尝试删除和选词上屏后两条记录的权重均未改变。

在另一个空白模拟器上为上述命令加 `--migration`，主机需安装 `rime_dict_manager`。专项通过 Rime 全拼和自然码实际选词，切到 Feelime 后确认没有自动带入学习记录。导出后调用[离线迁移工具](../../docs/design/userdata.md)，连续两次导入同一个文件，核对全拼、九宫格和四种双拼的首选以及 SQLite 中的权重。

常规 APK 新增 25,022,463 字节的词库和 125,368 字节的 arm64 库（压缩前）。普通文本和拼音索引在 APK 中压缩。首次使用内置拼音索引时，解压到应用私有目录并校验大小和 SHA-256，后续按摘要复用只读映射，占用约 24 MiB 存储。ONNX 模型、vocab 和 tokens.txt 保持未压缩。使用 bundletool 1.18.0 按 Android 14、arm64-v8a、420 dpi、zh-CN 生成 Play Release 分包，与直装 Release 对照。16 项相关资产和动态库的 CRC 均一致，两边 DEX 均保留拼音、基础词库编译和 Hunspell 的 JNI 类名与方法名。这里检查的是构建产物，设备回归使用调试包。

Android 14 模拟器固定使用 Feelime，完整直装调试包 424.8 MiB。通过模型清单校验后，扣除识别模型的 APK 占 96.5 MiB，预算 98.1 MiB。应用私有数据 73.6 MiB。依次加载全拼、日语、法语和俄语后，主进程 PSS 比英文 Direct 增加 69.5 MiB。这是模拟器读数，真机仍需单独验证 80 MiB 的发布标准。

### 移除 Rime 动态库的隔离测试

调试构建加 `-PfeelimeOnly=true` 可直接移除 Rime 和桥接库，固定使用 Feelime 并隐藏引擎切换。Release 不受此参数影响。

也可用独立调试包验证中文输入不依赖 Rime 运行库。常规包仍然保留两个引擎。下列工具只接受带数字后缀的独立 debug 包，复制后移除 libfeelime_rime.so 和依赖它的 libfeelime_smoke.so，再用一次性密钥签名。输入 APK 不变。法语和俄语通过独立的 Hunspell 接口加载。保留原有文本拼写表和笔画码表等数据资产。

```bash
export TMPDIR="$HOME/tmp/feelime-isolated"
mkdir -p "$TMPDIR"
export FEELIME_APP_ID_SUFFIX=.dev35 FEELIME_PKG=com.feelime.ime.dev35
./gradlew :app:assembleDirectDebug -PfeelimeModels=thin
scripts/verify/manual/isolate-chinese-apk.sh app/build/outputs/apk/direct/debug/app-direct-debug.apk "$TMPDIR/isolated.apk"
OUT_DIR="$TMPDIR/ui-dump" bash scripts/verify/ui-dump/build.sh
```

使用独占设备锁的临时 Android 14 模拟器，启动时加 `-read-only -no-snapshot`。在 x86_64 模拟器上把 `-qemu -append i8042.nokbd=1` 放在命令末尾，启动后检查 `adb shell am get-config` 包含 nokeys。仅设置 hw.keyboard=no 仍可能有虚拟 PS/2 键盘，导致系统限制分组键盘。设置 ANDROID_SERIAL 与 FEELIME_ADB_SERIAL 为同一序列号。每次使用未安装该包的空白环境，安装和运行测试时都持有该设备的锁。

```bash
export PYTHONPATH="$PWD/scripts/verify" FEELIME_VERIFY_FRESH_PROFILE=1
export FEELIME_UI_DUMP_JAR=/data/local/tmp/isolated-ui.jar
adb install -t "$TMPDIR/isolated.apk"
adb push "$TMPDIR/ui-dump/feelime-ui-dump.jar" "$FEELIME_UI_DUMP_JAR"
# 安装成功后系统可能仍在更新输入法列表。
svc="$FEELIME_PKG/com.feelime.ime.FeelimeService"
for i in $(seq 1 60); do
    adb shell ime list -a -s | grep -Fx "$svc" && break
    sleep 1
done
adb shell ime enable "$svc" || exit 1
# 第一台临时模拟器
python3 scripts/verify/manual/device_pinyin_engine_verify.py --isolated
python3 scripts/verify/manual/device_pinyin_base_verify.py --isolated --documents
# 第二台临时模拟器先重复上面的安装、推送和启用步骤，确保学习记录为空
python3 scripts/verify/manual/device_pinyin_backup_verify.py --isolated
python3 scripts/verify/manual/device_pinyin_addon_verify.py --isolated
python3 scripts/verify/manual/device_pinyin_engine_verify.py --isolated --languages
```

脚本会读回已安装的 APK，核对独立引擎和压缩的拼音词库，在切换系统输入法前先选择 Feelime。不要在此包里切回 Rime。迁移和回切测试仍使用原双引擎包。在双引擎包上单独传入 `--languages` 可以检查自研中文、法语、俄语、法语重音和 Rime 中文之间的切换。测试结束后关闭临时模拟器并清理临时目录。

### 分组键盘真机回归

使用没有连接物理键盘的手机、单独的 thin 调试包和上文的设备锁。启用该包的输入法，设置好 FEELIME_ADB_SERIAL、FEELIME_PKG 和 FEELIME_DEVICE_NO_APP_RESET=1，执行以下命令。

```sh
PYTHONPATH=scripts/verify python3 scripts/verify/manual/device_pinyin_addon_verify.py
```

在 CPH2423 上，内置 14 键全拼和自然码可连续点选 ni、hao、ma 上屏「你好吗」。全拼、自然码、小鹤、搜狗、紫光均可点选「你好」。分组码有多个读法，直接按空格提交当前首选，实测可能是「不好」或「不会」。脚本还会创建、安装、使用和删除全拼及自然码草稿。旧版 vv 别名用宿主回放验证，未覆盖任意第三方自定义 Rime 规则。

### 音形码表覆盖

单独验证音形切换时，使用持锁的临时 Android 模拟器和单独调试包。按前文设置 FEELIME_ADB_SERIAL、FEELIME_PKG、FEELIME_VERIFY_FRESH_PROFILE=1 和 FEELIME_UI_DUMP_JAR，运行以下命令。

```sh
PYTHONPATH=scripts/verify python3 scripts/verify/manual/device_pinyin_base_verify.py --shape
```

专项先确认没有 Rime 音形产物，使用系统文件选择器导入后再次检查。自研与 Rime 轮流输入 abcd，先验证「霏灵」，再将码表换成仅含「非零」的一行，检查磁盘源表和两个引擎的实际输出。测试在写入替换源时注入一次文件错误，核对之前的表仍可上屏。它还会在 Rime 下直接导入「飞灵」并切回自研核对。单跑 `--shape` 会额外导入一份只包含 Rime 偏好和空 Rime 用户词库的备份，检查原生索引重建与上屏。只限临时模拟器，恢复会覆盖现有数据。改用 `--documents` 会先通过界面切换中文引擎，测试基础词库和追加词条，再执行音形导入和切换。用 `--documents --fuzzy` 单独检查自定义基础词库下的模糊音变更，确认 Feelime 不编译 Rime 文件，切回 Rime 后补齐全拼和九宫格索引。

`replay.sh` 会在 128 MiB Java 堆限制下运行 ShapeSweep。它倒序生成 456,976 个四字母编码和一条低权重短码，逐条核对四码命中，再核对所有一至三码前缀的候选总数、短码优先级和补全顺序。数据在内存中生成，直接交给 Android 使用的音形解码器。输出的加载和遍历耗时来自宿主 JVM，不含文件选择、导入、界面和 Android 启动耗时。

### 拼音词库切换与失败恢复

沿用上面的临时模拟器和设备锁，运行以下命令。

```sh
PYTHONPATH=scripts/verify python3 scripts/verify/manual/device_pinyin_base_verify.py --documents --base
```

通过系统文件选择器导入拼音词库，回到内置后重新激活，检查两次操作均未生成 Rime 词典。临时移走源表使切换失败，确认 Feelime 仍能上屏「霏灵霏」。恢复源表后切回 Rime，核对同一词条，再回内置验证「你好」。

改用 `--documents --cached` 时，先生成 Rime 缓存，再恢复内置并从 Feelime 重新激活旧槽。打开新的模糊音组合后切回 Rime，核对首次会话没有降级，且全拼和九键的索引都已补齐。

### 拼音简体候选

运行上面的 `--documents --base` 专项，让两套引擎依次激活同一份词库。Android 14 模拟器上，两边均把「髮」「發」「发」合并成一个「发」，也都把「乾隆年間」转换为「乾隆年间」并上屏。宿主回放另测全拼、九宫格、自然码双拼的末页同音候选、追加短语和原串提交。

一次离线对照用本机 OpenCC 1.1 读取 APK 中的 TSPhrases.txt 和 TSCharacters.txt。旧版库要求配置分词，临时配置以 TSPhrases 做最长匹配，转换字典仍按词组、单字排列。逐行比较 4,623 个映射键和 654,012 个内置词条，转换后共有 7,180 行不同于输入，两种实现的输出逐行相同。此结果覆盖这些词面，不代表支持任意 OpenCC 配置。

### 分段选词的低频首字

宿主回放先检查单独输入 shi、ui 和 744 的全部 416 个词条。接着分别连打 shihao、uihk、744426，翻页选择「𬤊」后核对未选部分为 hao、hk、426，再选「好」上屏「𬤊好」。同一组输入还会在首音节后加撇号再测一次。

上面的隔离包词库测试会从文件选择器导入含有 55 个同音整词和 40 个额外同音首字的词库。实测输入 lingfei 后按顺序翻到第 40 个测试首字「儧」，无重复或遗漏。点选后仍可用 fei 选择「霏」上屏「儧霏」。这些读音只用于验证导入词库和分页。

### 大型拼音词库

使用同一套临时模拟器和设备锁。将 `FEELIME_FROST_DIR` 指向 rime-frost 版本 `96278d8` 的 `cn_dicts` 目录，使用默认自然码双拼，重新构建并部署支持 ZIP 文件名的 ui-dump 工具。运行以下命令。

```sh
PYTHONPATH=scripts/verify python3 scripts/verify/manual/device_pinyin_base_verify.py --documents --large
```

测试从 41448、8105、base、ext、others、tencent 六表生成 ZIP，添加引用子表的主文件和只在测试包出现的高权重词「霏灵霏」。通过系统文件选择器导入后，核对按原始子表字节计算的词库指纹、FPY 索引条数，并确认没有生成 Rime 基底。全拼、自然码双拼和九宫格都要先后上屏「霏灵霏」和原表中的「贝叶斯定理」。计时从点击文件到设置页显示目标词库生效，包含文件选择器返回和界面轮询。此计时不含压缩和传输。测试结束后删除临时词库。

Android 14 模拟器实测生成 996,448 条索引，占 39,913,303 字节。同一份不含主文件的包在优化前后各测一次，分别用时 9.10 秒和 6.23 秒。增加主文件后测得 7.46 秒，索引大小与条数一致。样本量有限，不能据此推算真机耗时。

### 切换和回退专项

用新的编号调试包执行 `-e recovery restricted`，让索引安装失败并检查禁止个性化的会话。全拼、双拼和九宫格须在重置后仍可上屏「你好」，且不改变 Feelime 偏好。

按下节方法构建、安装两个调试 APK，使用独占的空白模拟器和全新的编号包。给同一个 instrumentation 命令加 `-e recovery slot`，核对缺少源表时预编译失败保留 Rime、无可编码记录时保留旧槽并改用内置词库、恢复源表后切换成功，以及移除最后一项待补编数据后恢复 Rime。此专项会创建和删除临时词库槽。

另用一份未安装过该包的模拟器，或重建临时模拟器。只从应用 APK 移除 `libfeelime.so`，重新对齐并用同一调试密钥签署应用和测试 APK。安装后加 `-e recovery missing-library` 运行，验证会话实际使用 Rime、nihao 首选为「你好」、引擎偏好仍为 Feelime。两个专项均须看到 `BENCH_OK`，无需准备 benchmark.tsv。

### Android 双引擎按键对照

使用上面的 Nova 文件。脚本按样本编号的 SHA-256 排序，每个分组取 64 条，分别转成无分隔全拼、九宫格数字和自然码双拼。另取仓库中 172 条短测，分别输入全拼和九宫格。共 1,112 组输入。复测请用新的编号包，避免读取已有用户数据。以下命令在仓库根目录运行。设备须独占，先按项目约定取得设备锁。

```sh
python3 spikes/pinyin/device_benchmark.py "$d/benchmark.tsv" --nova "$d/nova.tsv"
export FEELIME_APP_ID_SUFFIX=.dev39
pkg=com.feelime.ime$FEELIME_APP_ID_SUFFIX
./gradlew :app:assembleDirectDebug :app:assembleDirectDebugAndroidTest \
  -PfeelimeModels=thin -PfeelimeEngineBench=true
# 在空闲测试设备安装 direct/debug 和 androidTest/direct/debug 下的两个 APK。
# 启动设置页，核对内置键盘 VERSION，与源码一致后再继续。
adb shell am start -W -n "$pkg/com.feelime.ime.SetupActivity"
adb shell run-as "$pkg" cat files/keyboard/built-in/VERSION
cat app/src/main/assets/keyboard/VERSION
for target in "$pkg" "$pkg.test"; do adb shell cmd package compile -m speed -f "$target"; done
adb shell -T "run-as $pkg sh -c 'cat >files/benchmark.tsv'" <"$d/benchmark.tsv"
adb shell am instrument -w "$pkg.test/com.feelime.ime.engine.EngineBenchmark"
# 检查 BENCH_OK 后取回记录。对照前一版时附加 --baseline 旧结果.tsv。
adb exec-out run-as "$pkg" cat files/benchmark-results.tsv >"$d/results.tsv"
python3 spikes/pinyin/device_benchmark.py "$d/benchmark.tsv" --results "$d/results.tsv"
```

每种布局的两个引擎各预热 20 次，逐条、逐轮交替先后顺序。关闭个性化、模糊音和神经重排。每条先重置，再逐键计时，含同步派发、JNI、候选生成和状态返回，排除重置、界面、进程通信和编辑器。重置会影响首键，报告分别给出首键、后续键和末键的第 95 百分位耗时。启动记录包含引擎创建和 Start，资源部署在计时前完成，后续布局会复用进程内缓存。

只统计末键后可见的前三个候选，要求原始键串一致、候选文字完整匹配答案。未实际点选或检查上屏后的剩余编码。三轮重复用于观察耗时波动，同一条答案只计一次。调试包预编译后仍有调试开销，不能据此推算正式版或端到端延迟。

JNI 的 decodeBatch 使用小端二进制记录，每条为 12 字节头和 UTF-8 文字。分数保留原始单精度，旧接口会先按小数点后六位舍入。FPY1 文件格式不变。自行指定 FEELIME_PINYIN_DIR 的实验包需要用当前 prepare-android.sh 重新生成动态库。

### 真机对照结果

CPH2423，Android 15，thin 直装调试包，键盘 3.76.28。基线和新版的解码代码分别对应整理分支历史后的 98a62c1 和 ad6d13f，基线加上了与新版相同的测试程序。两个包顺序测试，起始电池温度均为 17.7 °C。每个包共 139,116 次按键。第一轮主机连接中断，随后从设备取回完整结果，经校验包含全部六次启动、6,672 条试验和对应的逐键时间。第二轮收到 BENCH_OK。两版各自取回的文件均与设备文件摘要一致。

下表给出三轮逐键 P50 / P95 的中位数，单位为毫秒。最右两列为首选 / 前三命中条数。Rime 取第二个包里的测量结果。

| 测试集 | Feelime 文本传输 | Feelime 二进制传输 | Rime | Feelime 命中 | Rime 命中 |
|---|---:|---:|---:|---:|---:|
| 全拼短测 172 条 | 0.507 / 1.268 | 0.300 / 0.931 | 0.274 / 5.748 | 164 / 168 | 164 / 167 |
| 全拼 Nova 256 条 | 0.618 / 1.875 | 0.350 / 1.180 | 0.413 / 4.420 | 115 / 171 | 112 / 112 |
| 自然码 Nova 256 条 | 0.819 / 1.891 | 0.569 / 0.999 | 0.250 / 4.092 | 115 / 171 | 112 / 112 |
| 九键短测 172 条 | 1.738 / 2.338 | 1.536 / 2.059 | 2.848 / 21.315 | 153 / 167 | 147 / 161 |
| 九键 Nova 256 条 | 1.998 / 3.512 | 1.721 / 2.192 | 34.323 / 113.886 | 73 / 98 | 45 / 45 |

两版逐条对照，两个引擎各 3,336 次末键结果的键串匹配标志、候选数和前三项文字均无差异。之后的低频首字翻页改动另有宿主回放与隔离包上屏测试，未计入本表。

重置后首键的开销对短句影响较大。例如自然码首键 P95 为 Feelime 0.584、Rime 8.330 毫秒，去除首键后 P95 分别为 1.006 和 0.379 毫秒。九键 Nova 是连续输入长数字串，不点选侧栏，两个引擎首选都未达到三成。测试只比较各自的默认候选策略，所用词库处理和整句候选数量不同。样本不能代表真实用户分布。
