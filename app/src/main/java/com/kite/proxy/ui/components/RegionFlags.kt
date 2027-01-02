package com.kite.proxy.ui.components

/**
 * 节点名地区识别：把常见地区关键词映射为国旗 emoji（FlClash / Karing 式语义）。
 * 只做展示语义，不影响任何代理逻辑。
 */
object RegionFlags {
    // 关键词按优先级排列（先匹配更长/更明确的词）
    private val table = listOf(
        listOf("香港", "hongkong", "hong kong", "\\bHK\\b") to "🇭🇰",
        listOf("台湾", "臺灣", "台灣", "\\bTW\\b", "taiwan") to "🇹🇼",
        listOf("日本", "\\bJP\\b", "japan", "东京", "大阪", "tokyo", "osaka") to "🇯🇵",
        listOf("新加坡", "狮城", "\\bSG\\b", "singapore") to "🇸🇬",
        listOf("美国", "美國", "\\bUS\\b", "usa", "united states", "los angeles", "san jose", "seattle", "洛杉矶", "圣何塞", "西雅图", "硅谷") to "🇺🇸",
        listOf("韩国", "韓國", "\\bKR\\b", "korea", "首尔", "seoul") to "🇰🇷",
        listOf("英国", "英國", "\\bUK\\b", "\\bGB\\b", "london", "伦敦") to "🇬🇧",
        listOf("德国", "德國", "\\bDE\\b", "germany", "frankfurt", "法兰克福") to "🇩🇪",
        listOf("法国", "法國", "\\bFR\\b", "france", "paris", "巴黎") to "🇫🇷",
        listOf("加拿大", "\\bCA\\b", "canada", "toronto", "多伦多") to "🇨🇦",
        listOf("澳大利亚", "澳洲", "\\bAU\\b", "australia", "sydney", "悉尼") to "🇦🇺",
        listOf("俄罗斯", "俄羅斯", "\\bRU\\b", "russia", "moscow", "莫斯科") to "🇷🇺",
        listOf("印度", "\\bIN\\b", "india", "mumbai", "孟买") to "🇮🇳",
        listOf("土耳其", "\\bTR\\b", "turkey", "istanbul", "伊斯坦布尔") to "🇹🇷",
        listOf("荷兰", "荷蘭", "\\bNL\\b", "netherlands", "amsterdam", "阿姆斯特丹") to "🇳🇱",
        listOf("泰国", "\\bTH\\b", "thailand", "bangkok", "曼谷") to "🇹🇭",
        listOf("越南", "\\bVN\\b", "vietnam", "胡志明") to "🇻🇳",
        listOf("马来西亚", "\\bMY\\b", "malaysia", "吉隆坡") to "🇲🇾",
        listOf("菲律宾", "\\bPH\\b", "philippines", "马尼拉") to "🇵🇭",
        listOf("印尼", "印度尼西亚", "\\bID\\b", "indonesia", "雅加达") to "🇮🇩",
        listOf("阿根廷", "\\bAR\\b", "argentina") to "🇦🇷",
        listOf("巴西", "\\bBR\\b", "brazil") to "🇧🇷",
        listOf("澳门", "澳門", "\\bMO\\b", "macau", "macao") to "🇲🇴",
        listOf("中国", "\\bCN\\b", "china") to "🇨🇳",
    )

    private val compiled = table.map { (keys, flag) ->
        keys.map { key ->
            if (key.startsWith("\\b")) Regex(key, RegexOption.IGNORE_CASE) else Regex(key, RegexOption.IGNORE_CASE)
        } to flag
    }

    /** 识别节点名中的地区语义；已有国旗 emoji 的名称原样返回，未识别返回 null */
    fun detect(name: String): String? {
        if (name.any { it.isSurrogate() }) return null // 已含 emoji 国旗等代理对字符
        for ((regexes, flag) in compiled) {
            if (regexes.any { it.containsMatchIn(name) }) return flag
        }
        return null
    }
}
