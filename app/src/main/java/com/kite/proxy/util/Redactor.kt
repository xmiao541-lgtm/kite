package com.kite.proxy.util

/** 日志/配置导出脱敏（§5.11）：把凭据字段值替换为 *** */
object Redactor {
    private val FIELD = Regex(
        "(?i)\\b(password|passwd|uuid|private-key|pre-shared-key|secret|token|pbk|authorization|alterId)\\b(\\s*[:=]\\s*)([^\\s,}\"'\\]]+)"
    )

    fun sanitize(text: String): String = FIELD.replace(text, "$1$2***")
}
