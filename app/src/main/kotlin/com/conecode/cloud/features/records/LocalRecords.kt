package com.conecode.cloud.features.records

import android.content.ContentResolver
import android.content.ContentUris
import android.provider.CalendarContract.Instances
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.Telephony.Sms
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

internal object LocalRecords {
    fun read(resolver: ContentResolver, key: String): List<String> {
        val now = System.currentTimeMillis()
        val local = SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.getDefault())
        val day = SimpleDateFormat("yyyy-MM-dd",Locale.getDefault()).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val rows = linkedSetOf<String>()
        val (uri,fields,order) = when(key) {
            "contacts" -> Triple(Phone.CONTENT_URI,arrayOf(Phone.DISPLAY_NAME,Phone.NUMBER),Phone.DISPLAY_NAME+" ASC")
            "calendar" -> Triple(Instances.CONTENT_URI.buildUpon().apply {
                ContentUris.appendId(this,now)
                ContentUris.appendId(this,now+30L*86400000)
            }.build(),arrayOf(Instances.TITLE,Instances.BEGIN,Instances.END,Instances.ALL_DAY,Instances.EVENT_LOCATION),Instances.BEGIN+" ASC")
            "sms" -> Triple(Sms.Inbox.CONTENT_URI,arrayOf(Sms.ADDRESS,Sms.DATE,Sms.BODY),Sms.DATE+" DESC")
            else -> return emptyList()
        }
        resolver.query(uri,fields,null,null,order)?.use { c ->
            var scanned = 0
            while ((key != "sms" || scanned < 50) && c.moveToNext()) {
                scanned++
                val name = c.getString(0).orEmpty()
                val line = when(key) {
                    "contacts" -> "$name  ${c.getString(1).orEmpty()}"
                    "calendar" -> {
                        val time = if(c.getInt(3)==1) day.format(c.getLong(1))+" 全天" else local.format(c.getLong(1))+" 至 "+local.format(c.getLong(2))
                        "$name\n$time ${c.getString(4).orEmpty()}"
                    }
                    else -> {
                        val body = c.getString(2).orEmpty()
                        if (Regex("验证码|动态码|一次性密码|verification code|one.time code|\\bOTP\\b",RegexOption.IGNORE_CASE).containsMatchIn(body)) continue
                        "$name · ${local.format(c.getLong(1))}\n$body"
                    }
                }
                rows.add(line.trim())
            }
        } ?: error("provider unavailable")
        return rows.toList()
    }
}
