package com.feelime.ime

/** 默认方案的三件模型（流式识别、整句纠错、标点）在设置页作为一个整体出现：
 *  一张卡片、点一次下载、一个总进度。清单、安装目录、安装记录、下载地址都
 *  不动——已经下过其中几个的人只补缺的，旧版本照旧认得原来的目录。
 *
 *  没有做成字面的 ZIP（用户 2026-11-23 提的是「打成一个 zip 包，一次下载，
 *  超过 100M 分片，用户无感，UI 简化」）：这 7 个文件没有一个超过 100MB，
 *  分片用不上；整包要多占一份解压空间，坏一卷整套重下，还要迁移旧安装。
 *  用户能感知到的三件事（一次点击、一个进度、一张卡片）这里都有。 */
object DefaultModelSet {
    /** 设置页 state.models 里这一张卡片的 id；桥面的下载/删除也认它。 */
    const val ID = "default-set"

    /** 成员按 role 找（默认方案的三个 role，顺序即下载顺序），id 不在这里再写一遍。 */
    fun members(manifest: ModelManifest): List<ModelSpec> =
        AsrEngineKind.ROLES.mapNotNull(manifest::byRole)

    /** 这一件要不要走网络：随包带的和已下载的跳过。 */
    fun needsDownload(state: ModelStore.State): Boolean =
        state != ModelStore.State.BUILT_IN && state != ModelStore.State.INSTALLED

    data class Summary(
        /** 与单件模型同一套取值，另加 "partial"（部分就绪）。 */
        val state: String,
        val ready: Int,
        val total: Int,
        /** 落盘大小。 */
        val sizeBytes: Long,
        /** 还需要从网络拿的字节数。 */
        val downloadBytes: Long,
    )

    /** 卡片状态：有成员在下载/导入就说在下载/导入；有文件异常=异常（一件
     *  都没就绪时也一样，下过的文件坏了要说清楚，动作都是重新下载）；全部
     *  就绪=已安装（全随包=已随包提供）；部分就绪=部分；其余=未下载。 */
    fun summarize(members: List<Pair<ModelSpec, ModelStore.State>>): Summary {
        val states = members.map { it.second }
        val ready = states.count { !needsDownload(it) }
        val state = when {
            ModelStore.State.DOWNLOADING in states -> "downloading"
            ModelStore.State.IMPORTING in states -> "importing"
            ModelStore.State.BROKEN in states -> "broken"
            states.isEmpty() || ready == 0 -> "missing"
            ready == states.size ->
                if (states.all { it == ModelStore.State.BUILT_IN }) "built_in" else "installed"
            else -> "partial"
        }
        return Summary(
            state = state,
            ready = ready,
            total = states.size,
            sizeBytes = members.sumOf { it.first.totalBytes },
            downloadBytes = members.filter { needsDownload(it.second) }.sumOf { it.first.totalDownloadBytes },
        )
    }
}
