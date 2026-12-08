package dev.runtimeanalyzer

import android.app.Activity
import android.app.AppOpsManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.view.Gravity
import android.graphics.Color
import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

class MainActivity : Activity() {
    private val requestCode = 410
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(28, 32, 28, 32); setBackgroundColor(Color.rgb(17, 22, 35))
        }
        fun label(s: String) = TextView(this).apply { text=s; textSize=16f; setTextColor(Color.WHITE); setPadding(0,12,0,12) }
        root.addView(label("Runtime Analyzer\nمراقبة Ascent أثناء القراءة"))
        root.addView(label("1) اسمح بالظهور فوق التطبيقات\n2) فعّل Usage Access\n3) شغّل Shizuku وامنح الإذن"))
        val status = label("الحالة: لم يبدأ التسجيل")
        root.addView(status)
        root.addView(Button(this).apply { text="السماح بالنافذة العائمة"; setOnClickListener { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) } })
        root.addView(Button(this).apply { text="تفعيل Usage Access"; setOnClickListener { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } })
        root.addView(Button(this).apply { text="طلب صلاحية Shizuku"; setOnClickListener {
            if (Shizuku.pingBinder()) {
                if (Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED) status.text="Shizuku متصل ومصرّح"
                else Shizuku.requestPermission(requestCode)
            } else status.text="شغّل Shizuku أولاً"
        } })
        root.addView(Button(this).apply { text="إظهار زر المراقبة العائم"; setOnClickListener {
            if (!Settings.canDrawOverlays(this@MainActivity)) { status.text="امنح إذن الظهور أولاً"; return@setOnClickListener }
            startForegroundService(Intent(this@MainActivity, MonitorService::class.java).setAction(MonitorService.ACTION_SHOW))
            status.text="الزر العائم جاهز. افتح Ascent واضغطه لبدء جلسة المراقبة."
        } })
        setContentView(root)
        Shizuku.addRequestPermissionResultListener { code, result ->
            if (code == requestCode) status.text = if (result == PackageManager.PERMISSION_GRANTED) "Shizuku متصل ومصرّح" else "لم تُمنح صلاحية Shizuku"
        }
    }
}
