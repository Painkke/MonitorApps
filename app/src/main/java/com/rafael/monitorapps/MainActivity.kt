package com.rafael.monitorapps

import android.app.Activity
import android.app.AppOpsManager
import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private data class AppItem(
        val pkg: String,
        val label: String,
        val icon: Drawable?,
        val isSystem: Boolean,
        val screenMs: Long,      // tempo com o app na tela (últimos 7 dias)
        val backgroundMs: Long,  // tempo rodando serviço em primeiro plano/segundo plano (últimos 7 dias)
        val lastUsed: Long,      // último uso visível (0 = sem registro)
        val installed: Long      // data da instalação
    )

    private val day = 24L * 60 * 60 * 1000
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dateFmt = SimpleDateFormat("dd/MM/yyyy", Locale("pt", "BR"))

    private var mode = 0                   // 0 = consumo, 1 = esquecidos
    private val dayOptions = intArrayOf(30, 60, 90, 180, 365)
    private var dayIndex = 1               // começa em 60 dias
    private var cache: List<AppItem>? = null

    private lateinit var listBox: LinearLayout
    private lateinit var status: TextView
    private lateinit var btnConsumo: Button
    private lateinit var btnEsquecidos: Button
    private lateinit var btnDias: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
    }

    override fun onResume() {
        super.onResume()
        if (hasUsageAccess()) {
            cache = null
            load()
        } else {
            showPermissionScreen()
        }
    }

    // ---------- Interface ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(Color.parseColor("#F4F6F5"))
            setPadding(dp(12), dp(12), dp(12), 0)
        }

        root.addView(TextView(this).apply {
            text = "Monitor de Apps"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1E6F5C"))
        })

        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnConsumo = Button(this).apply {
            text = "Mais consumo"
            setOnClickListener { mode = 0; render() }
        }
        btnEsquecidos = Button(this).apply {
            text = "Não uso"
            setOnClickListener { mode = 1; render() }
        }
        tabs.addView(btnConsumo, LinearLayout.LayoutParams(0, -2, 1f))
        tabs.addView(btnEsquecidos, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(tabs)

        val tools = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnDias = Button(this).apply {
            setOnClickListener {
                dayIndex = (dayIndex + 1) % dayOptions.size
                mode = 1
                render()
            }
        }
        val btnBateria = Button(this).apply {
            text = "Bateria do sistema"
            setOnClickListener { openSystemBattery() }
        }
        tools.addView(btnDias, LinearLayout.LayoutParams(0, -2, 1f))
        tools.addView(btnBateria, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(tools)

        status = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(6), 0, dp(6))
        }
        root.addView(status)

        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(listBox) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        return root
    }

    private fun showPermissionScreen() {
        listBox.removeAllViews()
        status.text = ""
        listBox.addView(TextView(this).apply {
            text = "Para ver quais apps você usa e quanto tempo eles ficam ativos, " +
                "o Android exige que você libere o \"Acesso ao uso\" para este app.\n\n" +
                "Toque no botão abaixo, encontre \"Monitor de Apps\" na lista e ative a opção. " +
                "Depois volte para cá."
            textSize = 15f
            setPadding(dp(4), dp(16), dp(4), dp(16))
        })
        listBox.addView(Button(this).apply {
            text = "Liberar acesso ao uso"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
        })
    }

    private fun render() {
        val items = cache ?: return
        val days = dayOptions[dayIndex]
        btnDias.text = "Sem uso há $days dias"
        btnConsumo.alpha = if (mode == 0) 1f else 0.55f
        btnEsquecidos.alpha = if (mode == 1) 1f else 0.55f
        listBox.removeAllViews()

        if (mode == 0) {
            val ranked = items
                .filter { it.screenMs + it.backgroundMs > 60_000 }
                .sortedByDescending { it.screenMs + it.backgroundMs }
            status.text = "Últimos 7 dias, ordenado por tempo ativo (tela + segundo plano). " +
                "Quanto mais tempo ativo, maior tende a ser o gasto de bateria. " +
                "Para o percentual exato, use \"Bateria do sistema\"."
            ranked.forEachIndexed { i, a ->
                val bg = if (a.backgroundMs > 0) " · Segundo plano: ${fmtDur(a.backgroundMs)}" else ""
                addRow(a, "${i + 1}. ${a.label}", "Na tela: ${fmtDur(a.screenMs)}$bg")
            }
            if (ranked.isEmpty()) status.append("\n\nNenhum dado de uso encontrado ainda.")
        } else {
            val now = System.currentTimeMillis()
            val cutoff = now - days * day
            val forgotten = items
                .filter { !it.isSystem }
                .filter {
                    (it.lastUsed in 1 until cutoff) ||
                        (it.lastUsed == 0L && it.installed < cutoff)
                }
                .sortedBy { it.lastUsed }
            status.text = "${forgotten.size} apps instalados por você sem uso há mais de $days dias. " +
                "Toque em um app para abrir a tela dele e desinstalar ou limpar dados."
            forgotten.forEach { a ->
                val detail = if (a.lastUsed > 0) {
                    val ago = (now - a.lastUsed) / day
                    "Último uso: ${dateFmt.format(Date(a.lastUsed))} ($ago dias atrás)"
                } else {
                    "Sem registro de uso · instalado em ${dateFmt.format(Date(a.installed))}"
                }
                addRow(a, a.label, detail)
            }
        }
    }

    private fun addRow(a: AppItem, title: String, detail: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setBackgroundColor(Color.WHITE)
            setOnClickListener { openAppDetails(a.pkg) }
        }
        val icon = ImageView(this).apply { setImageDrawable(a.icon) }
        row.addView(icon, LinearLayout.LayoutParams(dp(40), dp(40)))

        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        texts.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(Color.BLACK)
        })
        texts.addView(TextView(this).apply {
            text = detail
            textSize = 13f
            setTextColor(Color.GRAY)
        })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))

        val lp = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
        listBox.addView(row, lp)
    }

    private fun fmtDur(ms: Long): String {
        val min = ms / 60_000
        val h = min / 60
        val m = min % 60
        return if (h > 0) "${h}h ${m}min" else "${m}min"
    }

    // ---------- Dados ----------

    private fun hasUsageAccess(): Boolean {
        val ops = getSystemService(APP_OPS_SERVICE) as AppOpsManager
        val result = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        }
        return result == AppOpsManager.MODE_ALLOWED
    }

    private fun load() {
        listBox.removeAllViews()
        status.text = "Analisando apps..."
        executor.execute {
            val items = try {
                collect()
            } catch (e: Exception) {
                mainHandler.post { status.text = "Erro ao ler dados: ${e.message}" }
                return@execute
            }
            mainHandler.post {
                cache = items
                render()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun collect(): List<AppItem> {
        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val packages = pm.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.packageName }
            .toSet() - packageName

        val usm = getSystemService(USAGE_STATS_SERVICE) as UsageStatsManager
        val now = System.currentTimeMillis()
        val week = usm.queryAndAggregateUsageStats(now - 7 * day, now)
        val longTerm = usm.queryAndAggregateUsageStats(now - 730 * day, now)

        return packages.mapNotNull { pkg ->
            try {
                val info = pm.getApplicationInfo(pkg, 0)
                val pkgInfo = pm.getPackageInfo(pkg, 0)
                val w = week[pkg]
                val l = longTerm[pkg]
                AppItem(
                    pkg = pkg,
                    label = pm.getApplicationLabel(info).toString(),
                    icon = try { pm.getApplicationIcon(info) } catch (e: Exception) { null },
                    isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                    screenMs = screenTime(w),
                    backgroundMs = backgroundTime(w),
                    lastUsed = maxOf(lastVisible(w), lastVisible(l)),
                    installed = pkgInfo.firstInstallTime
                )
            } catch (e: PackageManager.NameNotFoundException) {
                null
            }
        }
    }

    private fun screenTime(s: UsageStats?): Long {
        if (s == null) return 0
        return if (Build.VERSION.SDK_INT >= 29) s.totalTimeVisible else s.totalTimeInForeground
    }

    private fun backgroundTime(s: UsageStats?): Long {
        if (s == null || Build.VERSION.SDK_INT < 29) return 0
        return s.totalTimeForegroundServiceUsed
    }

    private fun lastVisible(s: UsageStats?): Long {
        if (s == null) return 0
        return if (Build.VERSION.SDK_INT >= 29) s.lastTimeVisible else s.lastTimeUsed
    }

    // ---------- Atalhos do sistema ----------

    private fun openAppDetails(pkg: String) {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))
        )
    }

    private fun openSystemBattery() {
        try {
            startActivity(Intent(Intent.ACTION_POWER_USAGE_SUMMARY))
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))
            } catch (e2: Exception) {
                Toast.makeText(this, "Não consegui abrir a tela de bateria", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
