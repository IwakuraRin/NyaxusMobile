package com.conecode.cloud.transport

import java.io.ByteArrayOutputStream
import java.io.InputStream

// Both callers consume only the first line and close the response afterwards.
internal fun InputStream.readBoundedLine(maxBytes: Int): String {
    val input = buffered()
    val bytes = ByteArrayOutputStream()
    while (true) {
        val value = input.read()
        if (value == -1) {
            require(bytes.size() > 0) { "缺少响应内容" }
            break
        }
        if (value == 10 || value == 13) break
        require(bytes.size() < maxBytes) { "响应超过长度限制" }
        bytes.write(value)
    }
    return bytes.toString("UTF-8")
}
