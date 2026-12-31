package com.kite.proxy.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class SubscriptionFetcherTest {
    @Test
    fun parseUserInfoFull() {
        val info = SubscriptionFetcher.parseUserInfo(
            "upload=1073741824; download=2147483648; total=10737418240; expire=1798761600"
        )!!
        assertEquals(1073741824L, info.upload)
        assertEquals(2147483648L, info.download)
        assertEquals(10737418240L, info.total)
        assertEquals(3221225472L, info.used)
        assertEquals(7516192768L, info.remaining)
        assertEquals(1798761600L, SubscriptionInfo.fromJson(info.toJson())!!.expire)
    }

    @Test
    fun parseUserInfoBlankReturnsNull() {
        assertNull(SubscriptionFetcher.parseUserInfo(null))
        assertNull(SubscriptionFetcher.parseUserInfo(""))
    }

    @Test
    fun parseTitleBase64() {
        val name = "我的机场 · 套餐"
        val encoded = Base64.getEncoder().encodeToString(name.toByteArray(Charsets.UTF_8))
        assertEquals(name, SubscriptionFetcher.parseTitle("base64:$encoded"))
    }

    @Test
    fun parseTitleContentDisposition() {
        assertEquals(
            "kite-sub.yaml",
            SubscriptionFetcher.parseTitle("attachment; filename=\"kite-sub.yaml\""),
        )
    }
}
