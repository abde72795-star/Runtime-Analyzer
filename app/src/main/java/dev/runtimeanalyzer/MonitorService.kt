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
        const val ACTION_DUMP = "dev.runtimeanalyzer.DUMP"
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
            ACTION_DUMP -> dumpPastLog()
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
                else addMarker()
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
                            try { wm.updateViewLayout(view,lp) } catch (_:Throwable) {}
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

    // Reads what logd already holds. Needs Shizuku only now, not while the target app was open.
    private fun dumpPastLog() {
        if (!running.compareAndSet(false,true)) { notifyDone("انتظر انتهاء العملية الجارية"); return }
        if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission()!=android.content.pm.PackageManager.PERMISSION_GRANTED) {
            running.set(false); notifyDone("Shizuku غير متصل أو غير مصرّح"); return
        }
        val stamp=SimpleDateFormat("yyyyMMdd_HHmmss",Locale.US).format(Date())
        val dir=File(File(getExternalFilesDir(null),"sessions"),"Ascent_${stamp}_past").apply { mkdirs() }
        Thread {
            var p:java.lang.Process?=null
            val result=try {
                p=newShizukuProcess(arrayOf("sh","-c","exec logcat -d -b main,system,crash -v threadtime 2>&1"))
                File(dir,"logcat.txt").outputStream().use { out -> p.inputStream.copyTo(out) }
                writeSummary(dir)
            } catch (t:Throwable) {
                note(dir,"dump: ${t.stackTraceToString()}"); "فشل حفظ السجل: ${t.cause ?: t}"
            } finally { try { p?.destroy() } catch (_:Throwable) {} }
            running.set(false)
            handler.post { notifyDone(result) }
        }.start()
    }

    private fun startLogcat(dir: File) {
        // Starts at the capture timestamp; bytes are copied and flushed as they arrive.
        val since=SimpleDateFormat("MM-dd HH:mm:ss.SSS",Locale.US).format(Date(startedAt))
        logThread=Thread {
            try {
                val p=newShizukuProcess(arrayOf("sh","-c","exec logcat -b main,system,crash -v threadtime -T '$since' 2>&1"))
                shellLog=p
                File(dir,"logcat.txt").outputStream().use { out ->
                    val buf=ByteArray(65536)
                    val input=p.inputStream
                    while (true) {
                        val n=input.read(buf)
                        if (n<0) break
                        out.write(buf,0,n); out.flush()
                    }
                }
                if (!stopRequested) note(dir,"logcat stream ended early")
            } catch (t:Throwable) {
                if (!stopRequested) note(dir,"logcat: ${t.stackTraceToString()}")
            }
        }.apply { name="RuntimeLogcat"; start() }
    }

    private fun startPerfetto(dir:File) {
        perfettoThread=Thread {
            try {
                val p=newShizukuProcess(arrayOf("sh","-c","exec perfetto -o - -t ${durationSeconds}s sched freq idle am wm gfx view binder_driver hal"))
                perfettoProcess=p
                var err=""
                val errThread=Thread { try { err=p.errorStream.bufferedReader().readText() } catch (_:Throwable) {} }.apply { start() }
                val trace=File(dir,"system_trace.pftrace")
                trace.outputStream().use { out -> p.inputStream.copyTo(out) }
                errThread.join(1000)
                val exit=try { p.waitFor() } catch (_:Throwable) { -1 }
                File(dir,"perfetto_status.txt").writeText("exit=$exit bytes=${trace.length()}\nstderr:\n$err\n")
            } catch(t:Throwable) {
                try { File(dir,"perfetto_status.txt").writeText("Perfetto stopped or failed: $t\n") } catch (_:Throwable) {}
            }
        }.apply { name="RuntimePerfetto"; start() }
    }

    private fun captureLoop(dir: File) {
        try {
            runShellToFile("logcat -g",File(dir,"log_buffer.txt"))
            runShellToFile("getprop ro.soc.model; getprop ro.hardware; getprop ro.board.platform",File(dir,"soc.txt"))
            runShellToFile("dumpsys package $targetPackage",File(dir,"package_info.txt"))
            runShellToFile("dumpsys gfxinfo $targetPackage reset",File(dir,"gfxinfo_reset.txt"))
            val end=startedAt+durationSeconds*1000L
            var tick=0
            while (!stopRequested && System.currentTimeMillis()<end) {
                val t=(System.currentTimeMillis()-startedAt)/1000
                File(dir,"samples.txt").appendText("\n##### t=${t}s ${clock()}\n"+runShell(sampleScript(),200_000))
                if (tick%10==0) File(dir,"meminfo.txt").appendText("\n##### t=${t}s\n"+runShell("dumpsys meminfo $targetPackage",60_000))
                tick++
                Thread.sleep(1500)
            }
            runShellToFile("dumpsys gfxinfo $targetPackage",File(dir,"gfxinfo.txt"))
            runShellToFile("dumpsys meminfo $targetPackage",File(dir,"meminfo_end.txt"))
        } catch (t:Throwable) {
            note(dir,t.stackTraceToString())
        } finally {
            stopRequested=true
            try { shellLog?.destroy() } catch (_:Throwable) {}
            try { perfettoProcess?.destroy() } catch (_:Throwable) {}
            try { perfettoThread?.join(3000) } catch (_:Throwable) {}
            try { logThread?.join(3000) } catch (_:Throwable) {}
            val elapsed=(System.currentTimeMillis()-startedAt)/1000
            File(dir,"session_info.txt").appendText("\nFinished: ${Date()}\nActual duration: ${elapsed}s\n")
            val result=try { writeSummary(dir) } catch (t:Throwable) { note(dir,"summary: $t"); "تعذر إنشاء الملخص" }
            running.set(false)
            handler.post {
                updateBubble("✓ DONE")
                startForeground(NOTIFICATION_ID,notification(result))
                notifyDone(result)
            }
        }
    }

    // One shell call per tick. Errors (permission denied, missing node) are kept in the output.
    private fun sampleScript():String = """
        PIDS=${'$'}(ps -A -o PID,NAME | grep -F '$targetPackage' | awk '{print ${'$'}1}')
        echo '== processes'; ps -A -o PID,PPID,RSS,NAME | grep -F '$targetPackage'
        echo '== threads'; for p in ${'$'}PIDS; do top -H -b -n 1 -q -p ${'$'}p -o PID,TID,%CPU,CMD,NAME | head -15; done
        echo '== gpu'; for f in /sys/kernel/gpu/gpu_busy /sys/kernel/gpu/gpu_clock /sys/kernel/gpu/gpu_model; do echo "${'$'}f: ${'$'}(cat ${'$'}f 2>&1)"; done
        echo '== cpu_khz'; for f in /sys/devices/system/cpu/cpu[0-9]*/cpufreq/scaling_cur_freq; do echo "${'$'}f ${'$'}(cat ${'$'}f 2>&1)"; done
        echo '== libs'; for p in ${'$'}PIDS; do echo "pid ${'$'}p"; grep -o '[^ /]*\.so${'$'}' /proc/${'$'}p/maps 2>&1 | sort -u | grep -i -E 'onnx|ncnn|tflite|llama|opencv|paddle|mlkit|vulkan|OpenCL|mali|eden|neural|ascent|denied'; done
    """.trimIndent()

    private fun clock()=SimpleDateFormat("HH:mm:ss.SSS",Locale.US).format(Date())
    private fun note(dir:File,s:String) { try { File(dir,"errors.txt").appendText("${clock()} $s\n") } catch (_:Throwable) {} }

    private fun addMarker() {
        val dir=sessionDir ?: return
        File(dir,"markers.txt").appendText("${clock()}\n")
        Toast.makeText(this,"علامة ${clock()}",Toast.LENGTH_SHORT).show()
    }

    private fun writeSummary(dir:File):String {
        val tags=Regex(" (Ascent\\w*|OcrTranslate|PageTranslator|TranslationManager|GoogleBatch)\\s*:")
        val evidence=Regex("(?i)nativeloader: Load .*com\\.rlmobile|Loading mlkit|delegate|accelerator name|ExecutionProvider|Start proc \\d+:com\\.rlmobile")
        val paddle=Regex("AscentOcrPaddle: (\\w+): \\d+ line\\(s\\) in (\\d+) ms")
        val counts=sortedMapOf<String,Int>()
        val found=LinkedHashMap<String,Int>()
        val times=sortedMapOf<String,MutableList<Int>>()
        var total=0
        var first=""; var last=""
        val log=File(dir,"logcat.txt")
        if (log.exists()) log.forEachLine { line ->
            total++
            if (line.length>18 && line[0].isDigit()) { if (first.isEmpty()) first=line.take(18); last=line.take(18) }
            tags.find(line)?.let { counts.merge(it.groupValues[1],1,Int::plus) }
            paddle.find(line)?.let { times.getOrPut(it.groupValues[1]) { mutableListOf() }.add(it.groupValues[2].toInt()) }
            if (evidence.containsMatchIn(line)) {
                val key=line.substringAfter(": ").take(220)
                if (found.size<150 || key in found) found.merge(key,1,Int::plus)
            }
        }
        val out=StringBuilder("SUMMARY\nlogcat lines: $total\nfirst: $first\nlast: $last\n\n[Ascent tags]\n")
        counts.forEach { (k,v) -> out.append("$k = $v\n") }
        out.append("\n[Paddle OCR ms per call]\n")
        times.forEach { (k,v) -> v.sort(); out.append("$k: calls=${v.size} min=${v.first()} median=${v[v.size/2]} max=${v.last()}\n") }
        out.append("\n[engines / libraries / delegates]\n")
        found.forEach { (k,v) -> out.append("${v}x $k\n") }
        File(dir,"00_summary.txt").writeText(out.toString())
        val hits=counts.values.sum()
        return if (hits>0) "اكتمل: $hits سطر من Ascent" else "تحذير: لم يُلتقط أي سطر من وسوم Ascent"
    }

    private fun newShizukuProcess(command:Array<String>):java.lang.Process {
        val method=Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
        )
        method.isAccessible=true
        return method.invoke(null,command,null,null) as java.lang.Process
    }

    private fun runShellToFile(command:String,file:File) {
        file.writeText(runShell(command, maxChars=1_500_000))
    }
    // No isAlive/exitValue: Shizuku's remote process throws IllegalArgumentException there.
    // The shell enforces the time limit and the pipe is read to EOF.
    private fun runShell(command:String,maxChars:Int):String {
        var p:java.lang.Process?=null
        return try {
            p=newShizukuProcess(arrayOf("timeout","10","sh","-c","{ $command\n} 2>&1"))
            val out=p.inputStream.bufferedReader().use { it.readText() }
            if (out.isEmpty()) "No output: $command\n" else out.take(maxChars)
        } catch(t:Throwable) { "COMMAND FAILED: $command\n${t.cause ?: t}\n" }
        finally { try { p?.destroy() } catch (_:Throwable) {} }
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
