package com.conecode.cloud.features.desktop

import android.annotation.SuppressLint
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

/** One audio direction per instance. Never retains samples on disk. */
internal class DesktopAudio(private val microphone: Boolean) : Closeable {
    private val active = AtomicBoolean(true)
    @Volatile private var connection: HttpsURLConnection? = null
    fun start(link: PrivateDesktop, session: String, ended:(String?)->Unit) {
        Thread({
            var error: String?=null
            try {
                val c=link.shared(if(microphone) "/microphone" else "/speaker",session)
                connection=c
                if(active.get()) {
                    if(microphone) capture(c) else play(c)
                }
            } catch(e:Exception){if(active.get())error=e.message ?: "音频连接失败"}
            finally {connection?.disconnect();connection=null;active.set(false);ended(error)}
        },if(microphone)"Nyaxus microphone" else "Nyaxus playback").start()
    }
    @SuppressLint("MissingPermission")
    private fun capture(c:HttpsURLConnection) {
        val min=AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
        require(min>0) { "手机不支持 16 kHz 录音" }
        val record=AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,16000,AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,maxOf(min,2560))
        var aec:AcousticEchoCanceler?=null
        try {
            check(record.state==AudioRecord.STATE_INITIALIZED)
            if(AcousticEchoCanceler.isAvailable())aec=runCatching { AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled=true } }.getOrNull()
            c.doOutput=true;c.requestMethod="POST";c.setChunkedStreamingMode(1280)
            c.setRequestProperty("Content-Type","application/octet-stream")
            c.outputStream.use { out ->
                if(!active.get())return@use
                record.startRecording()
                check(record.recordingState==AudioRecord.RECORDSTATE_RECORDING)
                val buffer=ByteArray(640)
                while(active.get()){
                    val n=record.read(buffer,0,buffer.size)
                    check(n>0) { "手机录音中断" }
                    if(active.get()){out.write(buffer,0,n);out.flush()}
                }
            }
            if(active.get())check(c.responseCode==204)
        } finally {
            if(record.recordingState==AudioRecord.RECORDSTATE_RECORDING)runCatching { record.stop() }
            aec?.release();record.release()
        }
    }
    private fun play(c:HttpsURLConnection) {
        check(c.responseCode==200) { "guest 未授权或音频设备不可用" }
        val min=AudioTrack.getMinBufferSize(48000,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT)
        require(min>0)
        val track=AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48000)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()).setBufferSizeInBytes(maxOf(min,9600)).build()
        try {
            track.play()
            c.inputStream.use { input ->
                val buf=ByteArray(8195);var carry=0
                while(active.get()){
                    val n=input.read(buf,carry,8192)
                    if(n<0)break
                    val total=n+carry;val aligned=total-total%4;var offset=0
                    while(offset<aligned && active.get()){
                        val count=track.write(buf,offset,aligned-offset)
                        check(count>0);offset+=count
                    }
                    carry=total-aligned
                    if(carry>0)System.arraycopy(buf,aligned,buf,0,carry)
                }
            }
        } finally {runCatching { track.pause();track.flush() };track.release()}
    }
    override fun close(){
        active.set(false)
        val c=connection
        if(c!=null)Thread { runCatching { c.disconnect() } }.start()
    }
}
