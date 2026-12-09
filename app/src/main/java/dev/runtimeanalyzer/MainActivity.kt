package dev.runtimeanalyzer

import android.app.Activity
import android.content.*
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.graphics.Color
import android.view.Gravity
import android.widget.*
import android.text.InputType
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import androidx.core.content.FileProvider
import rikka.shizuku.Shizuku

class MainActivity : Activity() {
    private val requestCode=410
    private lateinit var status:TextView
    private lateinit var packageInput:EditText
    private lateinit var durationInput:EditText
    private val permissionListener=Shizuku.OnRequestPermissionResultListener { code,result ->
        if(code==requestCode) status.text=if(result==android.content.pm.PackageManager.PERMISSION_GRANTED) "Shizuku: متصل ومصرّح" else "Shizuku: لم تُمنح الصلاحية"
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        Shizuku.addRequestPermissionResultListener(permissionListener)
        if(android.os.Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),411)
        val root=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL; setPadding(22,24,22,24)
            setBackgroundColor(Color.rgb(15,20,32))
        }
        fun text(value:String,size:Float=15f)=TextView(this).apply {
            text=value; textSize=size; setTextColor(Color.WHITE); setPadding(0,10,0,10)
        }
        fun button(value:String,action:()->Unit)=Button(this).apply {
            text=value; isAllCaps=false; setOnClickListener { action() }
        }
        root.addView(text("RUNTIME ANALYZER",22f))
        root.addView(text("محلل جلسات Ascent — Shizuku / Android"))
        status=text("الحالة: افحص الصلاحيات قبل بدء الجلسة")
        root.addView(status)
        root.addView(button("1 — السماح بالنافذة العائمة") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:$packageName")))
        })
        root.addView(button("2 — فتح Shizuku") {
            val launch=packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
            if(launch!=null) startActivity(launch) else status.text="ثبّت Shizuku وشغّله عبر Wireless Debugging"
        })
        root.addView(button("3 — طلب صلاحية Shizuku") {
            if(!Shizuku.pingBinder()) status.text="Shizuku غير متصل — شغّل الخدمة أولاً"
            else if(Shizuku.checkSelfPermission()==android.content.pm.PackageManager.PERMISSION_GRANTED) status.text="Shizuku: متصل ومصرّح"
            else Shizuku.requestPermission(requestCode)
        })
        root.addView(text("اسم حزمة Ascent المستهدف"))
        packageInput=EditText(this).apply {
            setSingleLine(true); setText("com.rlmobile.ascent"); setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY); setHint("مثال: com.example.reader")
        }
        root.addView(packageInput)
        root.addView(text("مدة التسجيل بالثواني (30–600)"))
        durationInput=EditText(this).apply {
            inputType=InputType.TYPE_CLASS_NUMBER; setSingleLine(true); setText("180")
            setTextColor(Color.WHITE)
        }
        root.addView(durationInput)
        root.addView(button("إظهار الزر العائم أعلى الشاشة") {
            if(!Settings.canDrawOverlays(this)) status.text="امنح إذن الظهور فوق التطبيقات أولاً"
            else {
                val pkg=packageInput.text.toString().trim().ifBlank { "com.rlmobile.ascent" }
                if(!pkg.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))) { status.text="اسم الحزمة غير صالح"; return@button }
                val seconds=durationInput.text.toString().toIntOrNull()?.coerceIn(30,600) ?: 180
                val show=Intent(this,MonitorService::class.java).apply { action=MonitorService.ACTION_SHOW; putExtra(MonitorService.EXTRA_PACKAGE,pkg); putExtra(MonitorService.EXTRA_DURATION,seconds) }
                startForegroundService(show)
                status.text="الزر ظاهر أعلى الشاشة. افتح Ascent واضغط ANALYZE لبدء التسجيل."
            }
        })
        root.addView(button("بدء جلسة من هنا") { startCapture() })
        root.addView(button("حفظ السجل السابق (بعد الخروج من Ascent)") {
            startForegroundService(Intent(this,MonitorService::class.java).setAction(MonitorService.ACTION_DUMP))
            status.text="جارٍ حفظ السجل — انتظر الإشعار"
        })
        root.addView(button("إيقاف التسجيل الحالي") {
            startService(Intent(this,MonitorService::class.java).setAction(MonitorService.ACTION_STOP))
            status.text="أُرسل طلب إيقاف التسجيل"
        })
        root.addView(text("الجلسات المحفوظة",18f))
        root.addView(button("تحديث قائمة الجلسات") { showSessions(root) })
        root.addView(button("نسخ أحدث تقرير نصي") { copyLatest() })
        root.addView(button("مشاركة أحدث تقرير نصياً") { shareLatest() })
        root.addView(button("تصدير الجلسة كاملة ZIP ومشاركتها") { shareLatestArchive() })
        root.addView(text("ملاحظة: التقاط GPU/NPU التفصيلي يعتمد على ما يكشفه إصدار النظام وتعريفات Samsung. غياب بيانات عداد لا يعني أن الوحدة لم تعمل."))
        val scroll=ScrollView(this).apply { addView(root) }
        setContentView(scroll)
    }
    private fun startCapture() {
        if(!Settings.canDrawOverlays(this)) { status.text="امنح إذن النافذة العائمة أولاً"; return }
        if(!Shizuku.pingBinder() || Shizuku.checkSelfPermission()!=android.content.pm.PackageManager.PERMISSION_GRANTED) {
            status.text="Shizuku غير جاهز أو لم تمنح الصلاحية"; return
        }
        val seconds=durationInput.text.toString().toIntOrNull()?.coerceIn(30,600) ?: 180
        val pkg=packageInput.text.toString().trim().ifBlank { "com.rlmobile.ascent" }
        if(!pkg.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))) { status.text="اسم الحزمة غير صالح"; return }
        val i=Intent(this,MonitorService::class.java).apply {
            action=MonitorService.ACTION_START
            putExtra(MonitorService.EXTRA_DURATION,seconds)
            putExtra(MonitorService.EXTRA_PACKAGE,pkg)
        }
        startForegroundService(i)
        status.text="بدأت جلسة $seconds ثانية للحزمة $pkg"
    }
    private fun sessions():List<File> {
        val dir=File(getExternalFilesDir(null),"sessions")
        return dir.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.name } ?: emptyList()
    }
    private fun report(file:File):String {
        val out=StringBuilder("RUNTIME ANALYZER — ${file.name}\n")
        file.listFiles()?.sortedBy { it.name }?.forEach { f ->
            if(f.isFile && f.extension in listOf("txt","csv","json")) {
                out.append("\n========== ${f.name} ==========\n")
                try { out.append(if(f.name=="logcat.txt") "(في ملف ZIP)" else f.readText().takeLast(60000)) } catch(t:Throwable) { out.append("READ ERROR: ${t.message}") }
                out.append('\n')
            }
        }
        return out.toString()
    }
    private fun copyLatest() {
        val latest=sessions().firstOrNull()
        if(latest==null) { status.text="لا توجد جلسات محفوظة بعد"; return }
        val text=report(latest)
        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("Runtime Analyzer report",text))
        status.text="نُسخ التقرير النصي للجلسة ${latest.name}. الملفات الكبيرة تبقى محفوظة داخل مجلد الجلسة."
    }
    private fun shareLatest() {
        val latest=sessions().firstOrNull()
        if(latest==null) { status.text="لا توجد جلسات محفوظة بعد"; return }
        val send=Intent(Intent.ACTION_SEND).apply { type="text/plain"; putExtra(Intent.EXTRA_SUBJECT,"Runtime Analyzer ${latest.name}"); putExtra(Intent.EXTRA_TEXT,report(latest)) }
        startActivity(Intent.createChooser(send,"مشاركة تقرير Runtime Analyzer"))
    }

    private fun shareLatestArchive() {
        val latest=sessions().firstOrNull()
        if(latest==null) { status.text="لا توجد جلسات محفوظة بعد"; return }
        try {
            val exports=File(getExternalFilesDir(null),"exports").apply { mkdirs() }
            val zip=File(exports,"${latest.name}.zip")
            ZipOutputStream(zip.outputStream().buffered()).use { zos ->
                latest.walkTopDown().filter { it.isFile }.forEach { file ->
                    val relative=file.relativeTo(latest).invariantSeparatorsPath
                    zos.putNextEntry(ZipEntry("${latest.name}/$relative"))
                    FileInputStream(file).use { input -> input.copyTo(zos) }
                    zos.closeEntry()
                }
            }
            val uri=FileProvider.getUriForFile(this,"$packageName.files",zip)
            val send=Intent(Intent.ACTION_SEND).apply {
                type="application/zip"; putExtra(Intent.EXTRA_STREAM,uri)
                putExtra(Intent.EXTRA_SUBJECT,"Runtime Analyzer ${latest.name}")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send,"إرسال ملف جلسة Runtime Analyzer"))
            status.text="تم تجهيز أرشيف الجلسة الكامل: ${zip.name}"
        } catch(t:Throwable) { status.text="فشل تصدير ZIP: ${t.message}" }
    }

    private fun showSessions(root:LinearLayout) {
        root.findViewWithTag<LinearLayout>("session_list")?.let { root.removeView(it) }
        val list=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; tag="session_list" }
        sessions().take(12).forEach { dir ->
            val b=Button(this).apply {
                text=dir.name; isAllCaps=false
                setOnClickListener {
                    val content=report(dir)
                    (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("Runtime Analyzer",content))
                    status.text="نُسخ تقرير ${dir.name}"
                }
            }
            list.addView(b)
        }
        root.addView(list)
    }
    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        super.onDestroy()
    }
}
