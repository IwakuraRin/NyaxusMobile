package com.conecode.cloud.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NetworkResponseTest {
    @Test fun readsOneLineWithOrWithoutDelimiter() {
        for (suffix in listOf("", "\r\nextra", "\nextra")) {
            assertEquals("完成", "完成$suffix".byteInputStream().readBoundedLine(6))
        }
    }

    @Test fun rejectsEmptyStreamOrTooManyBytes() {
        assertThrows(IllegalArgumentException::class.java) { "".byteInputStream().readBoundedLine(10) }
        assertThrows(IllegalArgumentException::class.java) { "完成".byteInputStream().readBoundedLine(5) }
    }
}
