package com.kite.proxy.util

import com.kite.proxy.parser.SubscriptionFetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 把用户输入变成"配置源文本"：
 *  - http(s) 链接 → 通过 SubscriptionFetcher 拉取订阅
 *  - 其它 → 当作 Clash YAML 原文
 */
object SourceLoader {
    suspend fun load(input: String): String = withContext(Dispatchers.IO) {
        val text = input.trim()
        if (text.startsWith("http://", ignoreCase = true) || text.startsWith("https://", ignoreCase = true)) {
            SubscriptionFetcher.fetch(text).raw
        } else {
            text
        }
    }
}
