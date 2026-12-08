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
import java.io.*
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.atomic.AtomicBoolean
import rikka.shizuku.Shizuku

class MonitorService : Service() {
    companion object {
        const val ACTION_SHOW = "dev.runtimeanalyzer.SHOW"
        const val ACTION_START = "dev.runtimeanalyzer.START"
        const val ACTION_STOP = "dev.runtimeanalyzer.STOP"
        const val EXTRA_DURATION = "duration_seconds"
        const val EXTRA_PACKAGE = "target_package"
        private const val CHANNEL = "runtime_capture"
        private const val NOTIFICATION_ID = 7
        private const val DONE_ID = 8
    }
    private lateinit var wm: WindowManager
    private var bubble: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private val handler = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    @Volatile private var stopRequested = false
    private var captureThread: Thread? = null
    private var logThread: Thread? = null
    private var shellLog: java.lang.Process? = null
    private var perfettoProcess: java.lang.Process? = null
    private var perfettoThread: Thread? = null
    private var sessionDir: File? = null
    private var durationSeconds = 180
    private var targetPackage = "com.rlmobile.ascent"
    private var startedAt = 0L

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        createChannel()
        startForeground(NOTIFICATION_ID, notification("جاهز — افتح Ascent واضغط ANALYZE"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SHOW -> {
                durationSeconds=intent.getIntExtra(EXTRA_DURATION,180).coerceIn(30,600)
                targetPackage=intent.getStringExtra(EXTRA_PACKAGE)?.trim()?.takeIf { it.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) } ?: targetPackage
                showBubble()
            }
            ACTION_START -> {
                durationSeconds = (intent.getIntExtra(EXTRA_DURATION, 180)).coerceIn(30, 600)
                targetPackage = intent.getStringExtra(EXTRA_PACKAGE)?.trim()?.takeIf { it.isNotEmpty() } ?: targetPackage
                beginCapture()
            }
            ACTION_STOP -> stopCapture("أوقف المستخدم التسجيل")
        }
        return START_NOT_STICKY
    }

    private fun showBubble() {
        if (bubble != null || !Settings.canDrawOverlays(this)) return
        val v = TextView(this).apply {
            text = "● ANALYZE"; textSize = 12f; setTextColor(Color.WHITE)
            setPadding(18, 12, 18, 12); setBackgroundColor(Color.rgb(87, 48, 170))
            gravity = Gravity.CENTER; elevation = 12f
            setOnClickListener {
                if (!running.get()) beginCapture()
                else Toast.makeText(this@MonitorService, "التسجيل جارٍ", Toast.LENGTH_SHORT).show()
            }
            setOnLongClickListener { stopCapture("أوقف من الزر العائم"); true }
            setOnTouchListener(object : View.OnTouchListener {
                private var downX=0f; private var downY=0f; private var startX=0; private var startY=0
                private var moved=false
                override fun onTouch(view: View, event: MotionEvent): Boolean {
                    val lp=params ?: return false
                    when(event.action) {
                        MotionEvent.ACTION_DOWN -> { downX=event.rawX; downY=event.rawY; startX=lp.x; startY=lp.y; moved=false; return false }
                        MotionEvent.ACTION_MOVE -> {
                            val dx=(event.rawX-downX).toInt(); val dy=(event.rawY-downY).toInt()
                            if (kotlin.math.abs(dx)>5 || kotlin.math.abs(dy)>5) moved=true
                            lp.gravity=Gravity.TOP or Gravity.START; lp.x=(startX+dx).coerceAtLeast(0); lp.y=(startY+dy).coerceAtLeast(0)
                            try { wm.updateViewLayout(v,lp) } catch (_:Throwable) {}
                            return moved
                        }
                        MotionEvent.ACTION_UP -> return moved
                    }
                    return false
                }
            })
        }
        val lp=WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply { gravity=Gravity.TOP or Gravity.CENTER_HORIZONTAL; y=42 }
        bubble=v; params=lp
        try { wm.addView(v,lp) } catch (_:Throwable) { bubble=null; params=null }
    }

    private fun beginCapture() {
        if (!running.compareAndSet(false,true)) return
        if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission()!=android.content.pm.PackageManager.PERMISSION_GRANTED) {
            running.set(false); updateBubble("SHIZUKU?"); notifyDone("لم يبدأ التسجيل: Shizuku غير متصل أو غير مصرّح"); return
        }
        stopRequested=false
        startedAt=System.currentTimeMillis()
        val stamp=SimpleDateFormat("yyyyMMdd_HHmmss",Locale.US).format(Date())
        val root=File(getExternalFilesDir(null),"sessions").apply { mkdirs() }
        sessionDir=File(root,"Ascent_$stamp").apply { mkdirs() }
        val dir=sessionDir!!
        File(dir,"session_info.txt").writeText(
            "Runtime Analyzer session\nStarted: ${Date(startedAt)}\nTarget package: $targetPackage\nDuration: $durationSeconds seconds\nAndroid: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})\nDevice: ${Build.MANUFACTURER} ${Build.MODEL}\nShizuku: granted\n"
        )
        File(dir,"capture_scope.txt").writeText(
            "This session records system-visible diagnostics only. GPU/NPU counters and private app internals may be unavailable on stock Android. A log entry naming a provider is evidence of a logged event, not proof of all model execution stages.\n"
        )
        startForeground(NOTIFICATION_ID,notification("جارٍ تسجيل Ascent — ${durationSeconds} ثانية"))
        startLogcat(dir)
        startPerfetto(dir)
        captureThread=Thread { captureLoop(dir) }.apply { name="RuntimeCapture"; start() }
        updateBubble("● REC")
    }

    private fun startLogcat(dir: File) {
        logThread=Thread {
            try {
                shellLog=newShizukuProcess(arrayOf("logcat","-v","threadtime"),null,null)
                val input=BufferedReader(InputStreamReader(shellLog!!.inputStream))
                val out=BufferedWriter(FileWriter(File(dir,"logcat.txt"),true))
                val signals=BufferedWriter(FileWriter(File(dir,"runtime_ai_events.txt"),true))
                val pattern=Regex("(?i)onnx|nnapi|neuralnetwork|paddle|ocr|vulkan|opengl|gles|gpu|npu|delegate|executionprovider|inpaint|opencv|bitmap|renderthread|surfaceflinger")
                while (running.get() && !stopRequested) {
                    val line=input.readLine() ?: break
                    out.write(line); out.newLine()
                    if(pattern.containsMatchIn(line)) { signals.write(line); signals.newLine() }
                    if (outSizeCounter++ % 40 == 0) { out.flush(); signals.flush() }
                }
                out.flush(); signals.flush(); out.close(); signals.close()
            } catch (t:Throwable) {
                try { File(dir,"logcat_error.txt").writeText(t.stackTraceToString()) } catch (_:Throwable) {}
            }
        }.apply { name="RuntimeLogcat"; start() }
    }
    @Volatile private var outSizeCounter=0

    private fun startPerfetto(dir:File) {
        perfettoThread=Thread {
            try {
                val command=arrayOf("perfetto","-o","-","-t","${durationSeconds}s","sched","freq","idle","am","wm","gfx","view","binder_driver","hal")
                perfettoProcess=newShizukuProcess(command,null,null)
                val out=File(dir,"system_trace.pftrace").outputStream().buffered()
                perfettoProcess!!.inputStream.use { input -> input.copyTo(out) }
                out.flush(); out.close()
                val exit=try { perfettoProcess?.waitFor() ?: -1 } catch (_:Throwable) { -1 }
                File(dir,"perfetto_status.txt").writeText("Perfetto exit code: $exit\nTrace bytes: ${File(dir,"system_trace.pftrace").length()}\n")
            } catch(t:Throwable) {
                try { File(dir,"perfetto_status.txt").writeText("Perfetto unavailable or denied: ${t.stackTraceToString()}") } catch (_:Throwable) {}
            }
        }.apply { name="RuntimePerfetto"; start() }
    }


    private fun captureLoop(dir: File) {
        val commands=linkedMapOf(
            "process_list.txt" to "ps -A",
            "target_pid.txt" to "pidof $targetPackage",
            "foreground_activity.txt" to "dumpsys activity activities",
            "activity_top.txt" to "dumpsys activity top",
            "cpu_snapshot.txt" to "top -b -n 1",
            "cpu_info.txt" to "cat /proc/cpuinfo",
            "memory_info.txt" to "cat /proc/meminfo",
            "thermal_info.txt" to "dumpsys thermalservice",
            "gpu_service.txt" to "dumpsys gpu",
            "graphics_service.txt" to "dumpsys SurfaceFlinger",
            "nnapi_services.txt" to "dumpsys android.hardware.neuralnetworks",
            "activity_services.txt" to "dumpsys activity services",
            "package_info.txt" to "dumpsys package $targetPackage",
            "app_meminfo.txt" to "dumpsys meminfo $targetPackage",
            "app_gfxinfo.txt" to "dumpsys gfxinfo $targetPackage"
        )
        try {
            File(dir,"device_timeline.csv").writeText("elapsed_seconds,wall_time,metric,value\n")
            File(dir,"command_index.txt").writeText(commands.entries.joinToString("\n") { "${it.key} <= ${it.value}" })
            commands.forEach { (name,cmd) ->
                if (stopRequested) return@forEach
                runShellToFile(cmd,File(dir,name))
            }
            val end=startedAt+durationSeconds*1000L
            var tick=0
            while (!stopRequested && System.currentTimeMillis()<end) {
                val elapsed=(System.currentTimeMillis()-startedAt)/1000
                val now=Date().toString()
                val samples=linkedMapOf(
                    "top" to "top -b -n 1",
                    "meminfo" to "dumpsys meminfo $targetPackage",
                    "gfxinfo" to "dumpsys gfxinfo $targetPackage",
                    "thermal" to "dumpsys thermalservice"
                )
                for ((key,cmd) in samples) {
                    if (stopRequested) break
                    val result=runShell(cmd, maxChars=18000)
                    appendTimeline(dir,elapsed,now,key,result)
                    if (tick==0 || key=="top") appendSnapshot(dir,elapsed,key,result)
                }
                tick++
                val left=end-System.currentTimeMillis()
                if (left>0) Thread.sleep(minOf(5000L,left))
            }
            runShellToFile("dumpsys gfxinfo $targetPackage reset",File(dir,"gfxinfo_reset_result.txt"))
        } catch (t:Throwable) {
            File(dir,"capture_error.txt").appendText(t.stackTraceToString())
        } finally {
            stopRequested=true
            try { shellLog?.destroy() } catch (_:Throwable) {}
            try { perfettoProcess?.destroy() } catch (_:Throwable) {}
            try { perfettoThread?.join(1500) } catch (_:Throwable) {}
            try { logThread?.join(1500) } catch (_:Throwable) {}
            val elapsed=(System.currentTimeMillis()-startedAt)/1000
            File(dir,"session_info.txt").appendText("\nFinished: ${Date()}\nActual duration: ${elapsed}s\n")
            File(dir,"session_complete.txt").writeText("Capture finished. Review capture_scope.txt for platform limitations.\n")
            running.set(false)
            handler.post {
                updateBubble("✓ DONE")
                startForeground(NOTIFICATION_ID,notification("اكتمل التسجيل — التقرير محفوظ"))
                notifyDone("اكتمل تسجيل Ascent. افتح Runtime Analyzer لنسخ التقرير أو مشاركته.")
            }
        }
    }

    private fun newShizukuProcess(command:Array<String>):java.lang.Process {
        val method=Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
        )
        method.isAccessible=true
        return method.invoke(null,command,null,null) as java.lang.Process
    }

    private fun runShellToFile(command:String,file:File) {
        try { file.writeText(runShell(command, maxChars=1_500_000)) }
        catch(t:Throwable) { file.writeText("COMMAND FAILED: $command\n${t.stackTraceToString()}") }
    }
    private fun runShell(command:String,maxChars:Int):String {
        var p:java.lang.Process?=null
        return try {
            p=newShizukuProcess(arrayOf("sh","-c",command),null,null)
            val reader=BufferedReader(InputStreamReader(p.inputStream))
            val out=StringBuilder()
            val started=System.currentTimeMillis()
            while (out.length<maxChars && System.currentTimeMillis()-started<4500) {
                if (reader.ready()) {
                    val line=reader.readLine() ?: break
                    out.append(line).append('\n')
                } else {
                    if (!p.isAlive) break
                    Thread.sleep(40)
                }
            }
            if (out.isEmpty()) "No output (command may be unavailable or permission-restricted): $command\n" else out.toString()
        } catch(t:Throwable) { "COMMAND FAILED: $command\n${t.javaClass.simpleName}: ${t.message}\n" }
        finally { try { p?.destroy() } catch (_:Throwable) {} }
    }
    private fun appendTimeline(dir:File,elapsed:Long,wall:String,key:String,value:String) {
        val compact=value.replace("\r","").replace("\n"," | ").replace(",",";").take(1200)
        File(dir,"device_timeline.csv").appendText("$elapsed,$wall,$key,\"$compact\"\n")
    }
    private fun appendSnapshot(dir:File,elapsed:Long,key:String,value:String) {
        File(dir,"periodic_${key}.txt").appendText("\n===== t= ${elapsed}s =====\n$value\n")
    }
    private fun stopCapture(reason:String) {
        if (!running.get()) { stopSelf(); return }
        stopRequested=true
        sessionDir?.let { File(it,"stop_reason.txt").writeText(reason) }
        updateBubble("STOPPING")
    }
    private fun updateBubble(s:String) { handler.post { bubble?.text=s } }
    private fun notifyDone(message:String) {
        val n=Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Runtime Analyzer").setContentText(message).setAutoCancel(true).build()
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(DONE_ID,n)
    }
    private fun notification(s:String)=Notification.Builder(this,CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_warning).setContentTitle("Runtime Analyzer")
        .setContentText(s).setOngoing(true).build()
    private fun createChannel() {
        if(Build.VERSION.SDK_INT>=26) (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(NotificationChannel(CHANNEL,"Runtime capture",NotificationManager.IMPORTANCE_LOW))
    }
    override fun onDestroy() {
        stopRequested=true
        try { shellLog?.destroy() } catch (_:Throwable) {}
        try { perfettoProcess?.destroy() } catch (_:Throwable) {}
        try { bubble?.let { wm.removeView(it) } } catch (_:Throwable) {}
        bubble=null; params=null
        super.onDestroy()
    }
    override fun onBind(intent:Intent?)=null
}
