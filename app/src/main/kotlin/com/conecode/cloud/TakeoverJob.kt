package com.conecode.cloud

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import com.conecode.cloud.transport.SecureTransport
import com.conecode.cloud.transport.mobileServerBase
import com.conecode.cloud.transport.readBoundedLine
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

class TakeoverJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        executor.execute {
            val retry = !runCatching { sync(applicationContext) }.isSuccess
            Handler(Looper.getMainLooper()).post { jobFinished(params, retry) }
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = true

    companion object {
        private const val JOB = 4107
        private const val CHANNEL = "cloud_takeover"
        private val executor = Executors.newSingleThreadExecutor()
        private val checking = AtomicBoolean(false)
        private val pending = AtomicBoolean(false)

        fun enable(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (!manager.areNotificationsEnabled()) return
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (jobs.getPendingJob(JOB) == null) {
                val job = JobInfo.Builder(JOB, ComponentName(context, TakeoverJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(15 * 60_000L)
                    .build()
                jobs.schedule(job)
            }
        }

        fun check(context: Context) {
            pending.set(true)
            if (!checking.compareAndSet(false,true)) return
            executor.execute {
                try {
                    while (pending.getAndSet(false)) runCatching { sync(context) }
                } finally {
                    checking.set(false)
                    if (pending.get()) check(context)
                }
            }
        }

        private fun sync(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (!manager.areNotificationsEnabled()) return
            val prefs = context.getSharedPreferences("conecode_prefs",Context.MODE_PRIVATE)
            fun base() = mobileServerBase(prefs.getString("server_url",null)) ?: if (prefs.contains("server_url")) "" else BuildConfig.DEFAULT_SERVER_URL
            val origin = base()
            if (mobileServerBase(origin) == null) return
            val endpoint = URL("$origin/api/tasks/takeovers/stream")
            val cookies = CookieManager.getInstance()
            val cookie = cookies.getCookie(endpoint.toString())
            var snapshot = JSONObject()
            if (!cookie.isNullOrBlank()) {
                val conn = SecureTransport.open(context, endpoint)
                try {
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 8000
                    conn.readTimeout = 8000
                    conn.useCaches = false
                    conn.setRequestProperty("Cookie",cookie)
                    conn.setRequestProperty("Accept","text/event-stream")
                    when (conn.responseCode) {
                        200 -> conn.inputStream.use { input ->
                            val line = input.readBoundedLine(1024 * 1024)
                            require(line.startsWith("data: "))
                            snapshot = JSONObject(line.removePrefix("data: "))
                        }
                        401,403 -> Unit
                        else -> error("Unable to check takeover requests")
                    }
                } finally { conn.disconnect() }
            }
            if (base() != origin || cookies.getCookie(endpoint.toString()) != cookie) return
            manager.createNotificationChannel(NotificationChannel(CHANNEL,"云电脑任务提醒",NotificationManager.IMPORTANCE_HIGH))
            if (manager.getNotificationChannel(CHANNEL).importance == NotificationManager.IMPORTANCE_NONE) return
            val previous = JSONObject(prefs.getString("takeover_notices","{}") ?: "{}")
            val next = JSONObject()
            val session = snapshot.optString("session")
            val requests = snapshot.optJSONArray("requests") ?: org.json.JSONArray()
            val takeovers = (0 until requests.length()).map { requests.getJSONObject(it).getString("id") }.toSet()
            val goals = snapshot.optJSONObject("goals")
            val followed = goals?.optJSONArray("updates") ?: org.json.JSONArray()
            val progress = (0 until followed.length()).associate {
                val item = followed.getJSONObject(it)
                item.getString("task") to item.getLong("seq")
            }
            val day = goals?.optLong("day") ?: 0L
            if (day > 0L) requests.put(JSONObject().put("id","daily").put("seq",day).put("status","daily"))
            val updates = snapshot.optJSONArray("updates")
            for (i in 0 until (updates?.length() ?: 0)) {
                val update = updates!!.getJSONObject(i)
                if (update.getString("id") !in takeovers) requests.put(update)
            }
            val included = (0 until requests.length()).map { requests.getJSONObject(it).getString("id") }.toSet()
            for ((task, seq) in progress) if (task !in included) {
                requests.put(JSONObject().put("id", task).put("seq", seq).put("status", "progress"))
            }
            for (i in 0 until requests.length()) {
                val request = requests!!.getJSONObject(i)
                val id = request.getString("id")
                val seq = request.getLong("seq")
                val goal = id == "daily" || (id !in takeovers && progress[id] == seq)
                val target = Uri.parse("$origin/mobile").buildUpon()
                    .appendQueryParameter("session",session).appendQueryParameter("task",id)
                    .apply { if (goal) appendQueryParameter("goals","1") }.build()
                val tag = "$origin/mobile?session=$session&task=$id"
                next.put(tag,seq)
                if (previous.optLong(tag) == seq) continue
                val intent = Intent(context,MainActivity::class.java).setAction("com.conecode.cloud.TAKEOVER").setData(target)
                val open = PendingIntent.getActivity(context,0,intent,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val notification = Notification.Builder(context,CHANNEL)
                    .setSmallIcon(R.drawable.ic_takeover)
                    .setColor(0xFF955100.toInt())
                    .setContentTitle(if (id == "daily") "今日目标汇总已就绪"
                    else if (goal) "跟进的目标有新进展"
                    else when (request.optString("status")) {
                        "awaiting_reply" -> "Nyaxus 有问题等你回复"
                        "waiting_approval" -> "任务需要审批"
                        "failed" -> "云电脑任务出错"
                        "completed" -> "云电脑任务已完成"
                        "" -> "云电脑需要接管"
                        else -> "任务有新进展"
                    })
                    .setContentText(when {
                        request.optString("status") == "awaiting_reply" -> "点按回到原对话，回复后继续执行。"
                        goal -> "点按查看目标。"
                        else -> "点按查看对应任务。"
                    })
                    .setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setContentIntent(open).setAutoCancel(true).build()
                manager.notify(tag,JOB,notification)
            }
            for (tag in previous.keys()) if (!next.has(tag)) manager.cancel(tag,JOB)
            prefs.edit().putString("takeover_notices",next.toString()).apply()
        }
    }
}
