# libfeelime

独立的 C++20 中文拼音解码库，提供 [C 接口](include/feelime.h)。主机构建只需要 CMake 和 C/C++ 编译器，无需 Android SDK、JVM、librime 或网络。库本身不含词典，也不读写用户偏好。

## 构建和测试

从仓库根目录执行。默认构建静态库，下面显式构建共享库。

```sh
cmake -S libfeelime -B build/native -DBUILD_SHARED_LIBS=ON -DCMAKE_BUILD_TYPE=Release
cmake --build build/native --parallel
ctest --test-dir build/native --output-on-failure
cmake --install build/native --prefix "$PWD/build/sdk"
```

[纯 C 测试](tests/api.c) 会生成一份小词库，验证编译、加载、增量查询、拼写映射、九宫格、候选翻页和损坏索引拒绝。SDK 安装目录下的 include 和 lib 可单独交给调用方。当前验证平台为 Linux 和 Android arm64，使用小端字节序和 POSIX 文件接口。

## 词库与输入

用 Python 3.11 或更新版本，从本仓库已固定的源表生成生产索引。词典来源、许可证和摘要见 [第三方清单](../third_party/manifest.json)。重新分发词典时需同时遵循相应许可。

```sh
python3 -B libfeelime/tools/pack.py scripts/data/luna_pinyin.table.txt build/native/pinyin.fpy
```

调用方用只读映射或连续缓冲区提供 FPY1 字节。多个会话可以共用同一份只读数据。每个会话由一个线程串行操作。在关闭最后一个会话前，禁止释放、截断或覆盖原文件。

```c
#include <feelime.h>
#include <stdio.h>

int lookup(const void *data, size_t size) {
    fe_session *s = fe_open(data, size, NULL, 0, 0);
    if (!s) return -1;
    int count = fe_query(s, "nihao", 5);
    for (int i = 0; i < count; ++i) {
        fe_candidate item;
        if (fe_get(s, i, &item))
            printf("%.*s  %zu\n", (int)item.bytes, item.text, item.consumed);
    }
    fe_close(s);
    return count;
}
```

- `fe_open` 校验完整索引。空拼写表匹配原始全拼。双拼可直接传入 [自然码表](../app/src/main/assets/engine-data/rime/ziranma_double_pinyin.prism.txt) 等 UTF-8 制表符分隔的映射。每行前三列为按键串、标准音节、类型。按键串为空时沿用上一行。类型支持 `-`、`c`（简拼）、`typo`、`fuzzy`。九宫格传字母音节映射并设 `FE_T9`，分组布局使用 `FE_GROUPED`，导入词库有原样字母编码时用 `FE_LITERAL`。
- `fe_query` 接收当前未选部分的完整 ASCII 键串，最多 256 字节。追加、退格、移动光标后修改都复用最长公共前缀。空串重置。返回本批候选数，负值表示失败。
- `fe_get` 的下标从零开始。文字是带长度的 UTF-8 视图，需要跨次调用保留时，在下一次查询、翻页或关闭前复制。选中前缀后，从键串开头移除 `consumed` 个字节，重新查询剩余部分。该长度含显式分隔符，与汉字数和展示间距无关。
- `fe_next` 获取下一批，零表示已经没有更多结果。宿主保留旧候选并按消耗键数和词面去重。用 `fe_compile` 导入时，先输出到独立临时文件，确认成功后再原子替换。
- Android 的 [JNI 适配层](android/android.cpp) 保留 ByteBuffer 引用并批量传输结果。内置索引由构建清单和解压校验保证，用户索引在发布前完整验证。独立客户端始终通过公开接口校验。
- Android 在 Kotlin 中管理编辑事件、分段确认、布局投影、笔画与音形码表、个性化词序和备份。独立库提供拼音系列解码与词库编译。其他平台要自行对接编辑器、准备拼写表并管理用户数据。

## 双端回归

本地门禁的第一段会构建共享库并运行 C 测试。修改原生实现后，按 [重建和回放说明](../spikes/pinyin/README.md) 使用指定 NDK 重建 Android 动态库，并同步第三方清单中受影响的摘要。主机回放通过 JNI 对照 5,736 条输入，另覆盖低频翻页、用户词库、双拼和模糊音。
