package com.feelime.ime.nativeengine

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards the Feelime built-in Chinese lexicon against missing Chinese prefecture-level
 * cities, key districts/counties, modern CS/AI terms, and badly inverted homophone weights.
 */
class FeelimeLexiconGateTest {
    @Test
    fun prefectureCitiesKeyPlacesTechTermsAndWeightsAreCovered() {
        val prismSyllables = repoFile("app/src/main/assets/engine-data/rime/luna_pinyin.prism.txt")
            .useLines { seq ->
                seq.mapNotNull { line ->
                    val cols = line.split('\t')
                    cols.getOrNull(1)?.takeIf { it.isNotEmpty() }
                }.toHashSet()
            }

        val words = HashMap<String, Int>(700_000)
        val byPinyin = HashMap<String, MutableList<Pair<Int, String>>>(300_000)

        fun ingest(file: File, yamlHeader: Boolean) {
            var inBody = !yamlHeader
            file.forEachLine { raw ->
                if (!inBody) {
                    if (raw == "...") inBody = true
                    return@forEachLine
                }
                if (raw.isEmpty() || raw.startsWith("#")) return@forEachLine
                val parts = raw.split('\t')
                if (parts.size < 3) return@forEachLine
                val wt = parts[2].toIntOrNull() ?: return@forEachLine
                val word = parts[0]
                val py = parts[1].lowercase().replace("ü", "v")
                if (yamlHeader) {
                    for (syl in py.split(' ')) {
                        assertTrue("invalid syllable '$syl' in feelime-extra for '$word'", syl in prismSyllables)
                    }
                }
                val prev = words[word]
                if (prev == null || wt > prev) words[word] = wt
                byPinyin.getOrPut(py) { mutableListOf() }.add(wt to word)
            }
        }

        ingest(repoFile("scripts/data/luna_pinyin.table.txt"), yamlHeader = false)
        ingest(repoFile("scripts/research/rime-dicts/feelime-extra.dict.yaml"), yamlHeader = true)

        val prefectureCities = listOf(
            "北京", "上海", "天津", "重庆", "香港", "澳门",
            "石家庄", "唐山", "秦皇岛", "邯郸", "邢台", "保定", "张家口", "承德", "沧州", "廊坊", "衡水",
            "太原", "大同", "阳泉", "长治", "晋城", "朔州", "晋中", "运城", "忻州", "临汾", "吕梁",
            "呼和浩特", "包头", "乌海", "赤峰", "通辽", "鄂尔多斯", "呼伦贝尔", "巴彦淖尔", "乌兰察布",
            "沈阳", "大连", "鞍山", "抚顺", "本溪", "丹东", "锦州", "营口", "阜新", "辽阳", "盘锦", "铁岭", "朝阳", "葫芦岛",
            "长春", "吉林", "四平", "辽源", "通化", "白山", "松原", "白城",
            "哈尔滨", "齐齐哈尔", "鸡西", "鹤岗", "双鸭山", "大庆", "伊春", "佳木斯", "七台河", "牡丹江", "黑河", "绥化",
            "南京", "无锡", "徐州", "常州", "苏州", "南通", "连云港", "淮安", "盐城", "扬州", "镇江", "泰州", "宿迁",
            "杭州", "宁波", "温州", "嘉兴", "湖州", "绍兴", "金华", "衢州", "舟山", "台州", "丽水",
            "合肥", "芜湖", "蚌埠", "淮南", "马鞍山", "淮北", "铜陵", "安庆", "黄山", "滁州", "阜阳", "宿州", "六安", "亳州", "池州", "宣城",
            "福州", "厦门", "莆田", "三明", "泉州", "漳州", "南平", "龙岩", "宁德",
            "南昌", "景德镇", "萍乡", "九江", "新余", "鹰潭", "赣州", "吉安", "宜春", "抚州", "上饶",
            "济南", "青岛", "淄博", "枣庄", "东营", "烟台", "潍坊", "济宁", "泰安", "威海", "日照", "临沂", "德州", "聊城", "滨州", "菏泽",
            "郑州", "开封", "洛阳", "平顶山", "安阳", "鹤壁", "新乡", "焦作", "濮阳", "许昌", "漯河", "三门峡", "南阳", "商丘", "信阳", "周口", "驻马店",
            "武汉", "黄石", "十堰", "宜昌", "襄阳", "鄂州", "荆门", "孝感", "荆州", "黄冈", "咸宁", "随州",
            "长沙", "株洲", "湘潭", "衡阳", "邵阳", "岳阳", "常德", "张家界", "益阳", "郴州", "永州", "怀化", "娄底",
            "广州", "韶关", "深圳", "珠海", "汕头", "佛山", "江门", "湛江", "茂名", "肇庆", "惠州", "梅州", "汕尾", "河源", "阳江", "清远", "东莞", "中山", "潮州", "揭阳", "云浮",
            "南宁", "柳州", "桂林", "梧州", "北海", "防城港", "钦州", "贵港", "玉林", "百色", "贺州", "河池", "来宾", "崇左",
            "海口", "三亚", "三沙", "儋州",
            "成都", "自贡", "攀枝花", "泸州", "德阳", "绵阳", "广元", "遂宁", "内江", "乐山", "南充", "眉山", "宜宾", "广安", "达州", "雅安", "巴中", "资阳",
            "贵阳", "六盘水", "遵义", "安顺", "毕节", "铜仁",
            "昆明", "曲靖", "玉溪", "保山", "昭通", "丽江", "普洱", "临沧",
            "拉萨", "日喀则", "昌都", "林芝", "山南", "那曲",
            "西安", "铜川", "宝鸡", "咸阳", "渭南", "延安", "汉中", "榆林", "安康", "商洛",
            "兰州", "嘉峪关", "金昌", "白银", "天水", "武威", "张掖", "平凉", "酒泉", "庆阳", "定西", "陇南",
            "西宁", "海东",
            "银川", "石嘴山", "吴忠", "固原", "中卫",
            "乌鲁木齐", "克拉玛依", "吐鲁番", "哈密",
            "台北", "高雄", "台中", "台南", "新竹", "桃园", "基隆",
        )
        val missingCities = prefectureCities.filter { it !in words }
        assertTrue("Missing prefecture cities: $missingCities", missingCities.isEmpty())

        val requiredExtras = listOf(
            "是的", "本机", "南平", "金华", "阜阳", "慈溪", "宜兴", "萧山", "仓山",
            "智能体", "词元", "张量", "候选栏", "发版", "竞态", "无线充", "端侧",
            "合入", "断连", "热更", "落盘", "浮层", "出包", "向量库",
            "极氪", "问界", "深度求索", "王兴", "黄峥", "梁文锋",
        )
        val missingExtras = requiredExtras.filter { it !in words }
        assertTrue("Missing required common/tech/place words: $missingExtras", missingExtras.isEmpty())

        // Verify calibrated rankings (highest weight per word on the reading)
        fun bestRank(py: String, word: String): Int {
            val merged = HashMap<String, Int>()
            for ((wt, w) in byPinyin[py].orEmpty()) {
                val cur = merged[w]
                if (cur == null || wt > cur) merged[w] = wt
            }
            val ordered = merged.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            return ordered.indexOfFirst { it.key == word } + 1
        }
        assertTrue("本机 should be #1 for ben ji", bestRank("ben ji", "本机") == 1)
        assertTrue("南平 should be #1 for nan ping", bestRank("nan ping", "南平") == 1)
        assertTrue("合入 should be #1 for he ru", bestRank("he ru", "合入") == 1)
        assertTrue("金华 should be in top 2 for jin hua", bestRank("jin hua", "金华") in 1..2)
        assertTrue("阜阳 should be in top 2 for fu yang", bestRank("fu yang", "阜阳") in 1..2)
    }

    private fun repoFile(path: String): File {
        val userDir = System.getProperty("user.dir") ?: error("user.dir is unavailable")
        var current = File(userDir).canonicalFile
        repeat(8) {
            val candidate = File(current, path)
            if (candidate.isFile) return candidate
            current = current.parentFile ?: return@repeat
        }
        error("could not locate $path from ${System.getProperty("user.dir")}")
    }
}
