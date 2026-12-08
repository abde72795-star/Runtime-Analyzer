package dev.runtimeanalyzer

import android.app.*
import android.content.*
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.*
import android.provider.Settings
import android.view.*
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.atomic.AtomicBoolean
import rikka.shizuku.Shizuku

class MonitorService : Service() {
    companion object {
        const val ACTION_SHOW = "dev.runtimeanalyzer.SHOW"
        private const val CHANNEL = "runtime_capture"
        private const val ASCENT_PACKAGE = "com.rlmobile.ascent"
        private const val DURATION_MS = 180_000L
    }
    private lateinit var wm: WindowManager
    private var bubble: View? = null
    private val handler = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private var captureThread: Thread? = null
    private var startedAt = 0L

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        createChannel()
        startForeground(7, notification("الزر العائم جاهز"))
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_SHOW) showBubble()
        return START_STICKY
    }
    private fun showBubble() {
        if (bubble != null || !Settings.canDrawOverlays(this)) return
        val v = TextView(this).apply {
            text = "● ANALYZE"; textSize=12f; setTextColor(Color.WHITE)
            setPadding(18,14,18,14); setBackgroundColor(Color.rgb(92,55,180))
            gravity=Gravity.CENTER
            setOnClickListener { if (!running.get()) beginCapture() else Toast.makeText(this@MonitorService,"التسجيل جارٍ",Toast.LENGTH_SHORT).show() }
            setOnLongClickListener { stopSelf(); true }
        }
        val p = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply { gravity=Gravity.TOP or Gravity.CENTER_HORIZONTAL; y=48 }
        bubble=v; wm.addView(v,p)
    }
    private fun beginCapture() {
        if (!running.compareAndSet(false,true)) return
        startedAt=System.currentTimeMillis()
        startForeground(7, notification("يسجل الآن لمدة 3 دقائق"))
        captureThread=Thread {
            val stamp=SimpleDateFormat("yyyyMMdd_HHmmss",Locale.US).format(Date())
            val dir=File(getExternalFilesDir(null),"sessions/Ascent_$stamp").apply { mkdirs() }
            val meta=File(dir,"session_info.txt")
            meta.writeText("Runtime Analyzer session\nStarted: $stamp\nPackage target: $ASCENT_PACKAGE\nDuration: 180 seconds\n")
            val log=File(dir,"logcat.txt")
            var proc: java.lang.Process?=null
            try {
                if (Shizuku.pingBinder() && Shizuku.checkSelfPermission()==android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    proc=Shizuku.newProcess(arrayOf("logcat","-v","threadtime"),null,null)
                    val reader=proc.inputStream.bufferedReader()
                    val out=log.bufferedWriter()
                    val end=System.currentTimeMillis()+DURATION_MS
                    while (System.currentTimeMillis()<end && running.get()) {
                        while (reader.ready()) { val line=reader.readLine() ?: break; out.appendLine(line) }
                        sample(dir)
                        Thread.sleep(1000)
                    }
                    out.flush(); out.close()
                } else {
                    log.writeText("Shizuku permission unavailable. Only app-level sampling could be captured.\n")
                    val end=System.currentTimeMillis()+DURATION_MS
                    while(System.currentTimeMillis()<end && running.get()) { sample(dir); Thread.sleep(1000) }
                }
            } catch (t: Throwable) { File(dir,"capture_error.txt").writeText(t.stackTraceToString()) }
            finally {
                try { proc?.destroy() } catch (_:Throwable) {}
                File(dir,"session_info.txt").appendText("\nFinished: ${Date()}\n")
                running.set(false)
                handler.post { startForeground(7,notification("اكتمل التسجيل — افتح التطبيق لنسخ التقرير")); updateBubble("✓ DONE") }
                val n=Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.stat_notify_sync).setContentTitle("Runtime Analyzer").setContentText("اكتمل تسجيل Ascent. افتح التطبيق لنسخ التقرير.").setAutoCancel(true).build()
                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(8,n)
            }
        }.apply { start() }
    }
    private fun sample(dir: File) {
        try {
            val f=File(dir,"device_samples.txt")
            val elapsed=(System.currentTimeMillis()-startedAt)/1000
            val rt=Runtime.getRuntime()
            f.appendText("t=${elapsed}s appPid=${Process.myPid()} heapUsed=${(rt.totalMemory()-rt.freeMemory())/1048576}MB heapMax=${rt.maxMemory()/1048576}MB\n")
        } catch (_:Throwable) {}
    }
    private fun updateBubble(s:String) { (bubble as? TextView)?.text=s }
    private fun notification(s:String)=Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_warning).setContentTitle("Runtime Analyzer").setContentText(s).setOngoing(true).build()
    private fun createChannel() { if(Build.VERSION.SDK_INT>=26) (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(NotificationChannel(CHANNEL,"Runtime capture",NotificationManager.IMPORTANCE_LOW)) }
    override fun onDestroy() { running.set(false); try { bubble?.let{wm.removeView(it)} } catch(_:Throwable){}; bubble=null; super.onDestroy() }
    override fun onBind(intent:Intent?)=null
}
