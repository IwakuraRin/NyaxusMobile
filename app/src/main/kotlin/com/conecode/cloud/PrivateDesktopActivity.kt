package com.conecode.cloud

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.conecode.cloud.features.desktop.DesktopAudio
import com.conecode.cloud.features.desktop.DesktopFrame
import com.conecode.cloud.features.desktop.DesktopPairing
import com.conecode.cloud.features.desktop.PrivateDesktop
import java.util.concurrent.Executors
import kotlin.math.min
import org.json.JSONObject

class PrivateDesktopActivity : AppCompatActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var image: ImageView
    private lateinit var connect: Button
    private var pair: DesktopPairing? = null
    private var link: PrivateDesktop? = null
    private var shown: DesktopFrame? = null
    private var generation = 0
    private var playback: DesktopAudio?=null
    private var microphone: DesktopAudio?=null
    private lateinit var sound:Button
    private lateinit var sendClip:Button
    private lateinit var receiveClip:Button
    private lateinit var mic:Button
    private var permissionGeneration = -1
    private val askMic=registerForActivityResult(ActivityResultContracts.RequestPermission()){ granted ->
        if(granted && permissionGeneration==generation && !isFinishing)toggleAudio(true)
        else if(!granted)status.text="未获得录音权限"
    }
    private fun syncAudioLabels(){
        val caps=shown?.permissions.orEmpty()
        if(::sendClip.isInitialized)sendClip.isEnabled="clipboard-write" in caps
        if(::receiveClip.isInitialized)receiveClip.isEnabled="clipboard-read" in caps
        if(::sound.isInitialized)sound.isEnabled=playback!=null || "speaker" in caps
        if(::mic.isInitialized)mic.isEnabled=microphone!=null || "microphone" in caps
        if(::sound.isInitialized)sound.text=if(playback==null)"播放云端声音" else "停止云端声音"
        if(::mic.isInitialized)mic.text=if(microphone==null)"开启手机麦克风" else "关闭手机麦克风"
    }
    private fun toggleAudio(isMic:Boolean){
        val existing=if(isMic)microphone else playback
        if(existing!=null){
            existing.close();if(isMic)microphone=null else playback=null
            syncAudioLabels();return
        }
        val channel=link ?:return
        val session=shown?.session ?:return
        val audio=DesktopAudio(isMic)
        if(isMic)microphone=audio else playback=audio
        syncAudioLabels()
        audio.start(channel,session){ error -> runOnUiThread {
            if((if(isMic)microphone else playback)===audio){
                if(isMic)microphone=null else playback=null
                syncAudioLabels();if(error!=null)status.text=error
            }
        } }
    }
    private fun shareText(send:Boolean){
        val channel=link ?:return
        val session=shown?.session ?:return
        val rev=generation
        val clipboard=getSystemService(android.content.ClipboardManager::class.java)
        val text=if(send)clipboard.primaryClip?.let { if(it.itemCount>0)it.getItemAt(0).text?.toString() else null } else null
        if(send && text==null){status.text="手机剪贴板没有可发送的文本";return}
        worker.execute {
            val result=runCatching { if(send){channel.sendText(session,text!!);""} else channel.receiveText(session) }
            runOnUiThread {
                if(generation!=rev)return@runOnUiThread
                result.onSuccess {
                    if(!send)clipboard.setPrimaryClip(android.content.ClipData.newPlainText("云电脑",it))
                    status.text=if(send)"已发送到云电脑剪贴板" else "已复制到手机剪贴板"
                }.onFailure { status.text=it.message ?: "剪贴板操作失败" }
            }
        }
    }
    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching {
            val json = contentResolver.openInputStream(uri)!!.use {
                val bytes = java.io.ByteArrayOutputStream()
                val buf = ByteArray(4096)
                while (true) {
                    val n = it.read(buf); if (n<0) break
                    require(bytes.size()+n<=32768); bytes.write(buf,0,n)
                }
                bytes.toString("UTF-8")
            }
            selectPair(json)
        }.onFailure { status.text = "无法读取配对文件" }
    }
    internal fun selectPair(json: String) {
        val value = DesktopPairing(JSONObject(json))
        disconnect()
        pair = value
        status.text = "受控端公钥指纹\n" + value.guestFingerprint + "\n本机授权指纹\n" + value.deviceFingerprint
        status.setTextIsSelectable(true)
        connect.isEnabled = true
    }
    private fun disconnect() {
        microphone?.close();microphone=null;playback?.close();playback=null;syncAudioLabels()
        generation++
        link?.close(); link=null;shown=null
        image.setImageDrawable(null);syncAudioLabels()
    }
    private fun requestFrame() {
        val selected = pair ?: return
        disconnect()
        val channel = PrivateDesktop(this,selected);link=channel
        status.text="正在通过中继连接 "+selected.origin.host
        connect.isEnabled=false
        val revision=generation
        worker.execute {
            val result=runCatching { channel.connect();channel.frame() }
            runOnUiThread {
                if (revision!=generation)return@runOnUiThread
                connect.isEnabled=true
                result.onSuccess { shown=it;syncAudioLabels();image.setImageBitmap(it.image);status.text="已收到首帧 · "+selected.origin.host }
                    .onFailure { disconnect();status.text=it.message ?: "连接失败" }
            }
        }
    }
    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val layout=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        status=TextView(this).apply { text="请选择由受控端所有者提供的配对文件" }
        image=ImageView(this).apply { scaleType=ImageView.ScaleType.FIT_CENTER;contentDescription="Linux 远控画面" }
        connect=Button(this).apply { text="连接受控端";isEnabled=false;setOnClickListener { requestFrame() } }
        layout.addView(Button(this).apply { text="导入远控配对";setOnClickListener { pick.launch(arrayOf("application/json","text/plain")) } })
        layout.addView(connect)
        val controls=HorizontalScrollView(this)
        val row=LinearLayout(this)
        fun button(label:String,action:()->Unit)=Button(this).apply { text=label;setOnClickListener { action() };row.addView(this) }
        sendClip=button("发送手机剪贴板"){shareText(true)}
        receiveClip=button("复制云端剪贴板"){shareText(false)}
        sound=button("播放云端声音"){toggleAudio(false)}
        mic=button("开启手机麦克风"){
            if(microphone!=null || (link!=null && shown!=null)){
                if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==android.content.pm.PackageManager.PERMISSION_GRANTED)toggleAudio(true)
                else {permissionGeneration=generation;askMic.launch(android.Manifest.permission.RECORD_AUDIO)}
            }
        }
        syncAudioLabels()
        controls.addView(row);layout.addView(controls);layout.addView(status);layout.addView(image,LinearLayout.LayoutParams(-1,0,1f));setContentView(layout)
        image.setOnTouchListener { _,event ->
            if (event.action!=MotionEvent.ACTION_UP)return@setOnTouchListener true
            val f=shown ?:return@setOnTouchListener true
            if ("control" !in f.permissions)return@setOnTouchListener true
            val channel=link ?:return@setOnTouchListener true
            val scale=min(image.width/1280f,image.height/720f)
            val x=(event.x-(image.width-1280*scale)/2)/scale
            val y=(event.y-(image.height-720*scale)/2)/scale
            if (!(x>=0 && x<1280 && y>=0 && y<720))return@setOnTouchListener true
            shown=null;connect.isEnabled=false;val revision=generation
            worker.execute {
                val ack=runCatching { channel.click(f,x.toInt(),y.toInt()) }
                val next=if(ack.isSuccess) runCatching { channel.frame() }.getOrNull() else null
                runOnUiThread {
                    if(revision!=generation)return@runOnUiThread
                    shown=next;syncAudioLabels();next?.let { image.setImageBitmap(it.image) }
                    connect.isEnabled=true
                    status.text=ack.fold({ "点击已确认 #"+it+if(next==null)" · 请重连刷新画面" else "" },{"未收到有效回执，请重连核对桌面"})
                }
            }
            true
        }
    }
    override fun onStop(){super.onStop();disconnect();connect.isEnabled=pair!=null;if(pair!=null) status.text="远控已断开"}
    override fun onDestroy(){disconnect();worker.shutdownNow();super.onDestroy()}
}
