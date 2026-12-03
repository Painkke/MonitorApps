package com.rafael.monitorapps

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.StatFs
import android.os.StrictMode
import android.os.storage.StorageManager
import android.provider.BaseColumns
import android.media.ThumbnailUtils
import android.provider.MediaStore
import android.provider.Settings
import android.util.Size
import android.webkit.MimeTypeMap
import android.widget.FrameLayout
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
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
        val backgroundMs: Long,  // tempo rodando em segundo plano (últimos 7 dias)
        val lastUsed: Long,      // último uso visível (0 = sem registro)
        val installed: Long,     // data da instalação
        val cacheBytes: Long     // tamanho do cache do app
    )

    private data class FoundFile(val file: File, val kind: String, val size: Long)

    private val day = 24L * 60 * 60 * 1000
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dateFmt = SimpleDateFormat("dd/MM/yyyy", Locale("pt", "BR"))

    private var mode = 0                   // 0 = consumo, 1 = esquecidos, 2 = limpeza
    private val dayOptions = intArrayOf(30, 60, 90, 180, 365)
    private var dayIndex = 1               // começa em 60 dias
    private var cache: List<AppItem>? = null
    private var foundFiles: MutableList<FoundFile>? = null
    private var scanning = false
    private val thumbExecutor = Executors.newFixedThreadPool(2)
    private val thumbs = HashMap<String, Bitmap>()

    private lateinit var listBox: LinearLayout
    private lateinit var status: TextView
    private lateinit var btnConsumo: Button
    private lateinit var btnEsquecidos: Button
    private lateinit var btnLimpeza: Button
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

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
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
            text = "Consumo"
            setOnClickListener { mode = 0; render() }
        }
        btnEsquecidos = Button(this).apply {
            text = "Não uso"
            setOnClickListener { mode = 1; render() }
        }
        btnLimpeza = Button(this).apply {
            text = "Limpeza"
            setOnClickListener { mode = 2; render() }
        }
        tabs.addView(btnConsumo, LinearLayout.LayoutParams(0, -2, 1f))
        tabs.addView(btnEsquecidos, LinearLayout.LayoutParams(0, -2, 1f))
        tabs.addView(btnLimpeza, LinearLayout.LayoutParams(0, -2, 1f))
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
        btnLimpeza.alpha = if (mode == 2) 1f else 0.55f
        listBox.removeAllViews()

        when (mode) {
            0 -> renderConsumo(items)
            1 -> renderEsquecidos(items, days)
            else -> renderLimpeza(items)
        }
    }

    private fun renderConsumo(items: List<AppItem>) {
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
    }

    private fun renderEsquecidos(items: List<AppItem>, days: Int) {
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

    private fun renderLimpeza(items: List<AppItem>) {
        // RAM e armazenamento (só informativo)
        val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mem)
        val ramUsed = mem.totalMem - mem.availMem
        val ramPct = if (mem.totalMem > 0) ramUsed * 100 / mem.totalMem else 0
        val stat = StatFs(Environment.getDataDirectory().path)
        status.text = "RAM: ${fmtSize(ramUsed)} em uso de ${fmtSize(mem.totalMem)} ($ramPct%). " +
            "O Android gerencia a RAM sozinho; RAM ocupada não é problema.\n" +
            "Armazenamento livre: ${fmtSize(stat.availableBytes)} de ${fmtSize(stat.totalBytes)}."

        // Arquivos esquecidos
        addHeader("Arquivos esquecidos")
        if (!hasFileAccess()) {
            addNote("Para procurar APKs esquecidos e arquivos grandes, libere o acesso aos arquivos.")
            listBox.addView(Button(this).apply {
                text = "Liberar acesso aos arquivos"
                setOnClickListener { requestFileAccess() }
            })
        } else {
            val files = foundFiles
            listBox.addView(Button(this).apply {
                text = when {
                    scanning -> "Procurando..."
                    files == null -> "Procurar arquivos"
                    else -> "Procurar de novo"
                }
                isEnabled = !scanning
                setOnClickListener { startScan() }
            })
            if (files != null) {
                if (files.isEmpty()) {
                    addNote("Nada encontrado. Seu armazenamento está limpo.")
                } else {
                    val apks = files.filter { it.kind == KIND_APK }
                    if (apks.size > 1) {
                        listBox.addView(Button(this).apply {
                            text = "Apagar todos os APKs (${apks.size} · ${fmtSize(apks.sumOf { it.size })})"
                            setOnClickListener { confirmDelete(apks) }
                        })
                    }
                    addNote("Arquivos grandes podem ser vídeos ou backups seus: confira antes de apagar.")
                    files.forEach { addFileRow(it) }
                }
            }
        }

        // Cache por app
        addHeader("Cache por app")
        addNote("Toque em um app e use \"Armazenamento\" → \"Limpar cache\". Limpar cache não apaga suas conversas nem fotos.")
        val withCache = items.filter { it.cacheBytes >= 1024 * 1024 }.sortedByDescending { it.cacheBytes }
        if (withCache.isEmpty()) addNote("Nenhum app com cache relevante.")
        withCache.take(40).forEach { a ->
            addRow(a, a.label, "Cache: ${fmtSize(a.cacheBytes)}")
        }
    }

    private fun addHeader(text: String) {
        listBox.addView(TextView(this).apply {
            this.text = text
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1E6F5C"))
            setPadding(dp(4), dp(14), 0, dp(4))
        })
    }

    private fun addNote(text: String) {
        listBox.addView(TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(dp(4), dp(2), dp(4), dp(6))
        })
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
        row.addView(textBlock(title, detail), LinearLayout.LayoutParams(0, -2, 1f))
        val lp = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
        listBox.addView(row, lp)
    }

    private fun addFileRow(f: FoundFile) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(6), dp(8))
            setBackgroundColor(Color.WHITE)
            setOnClickListener { openFile(f) }
        }

        // Miniatura (vídeos e fotos) com ▶ por cima dos vídeos
        val mime = mimeOf(f.file)
        val thumbBox = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#DDE3E0")) }
        val thumb = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        thumbBox.addView(thumb, FrameLayout.LayoutParams(-1, -1))
        if (mime.startsWith("video/")) {
            thumbBox.addView(TextView(this).apply {
                text = "▶"
                textSize = 20f
                setTextColor(Color.WHITE)
                setShadowLayer(6f, 0f, 0f, Color.BLACK)
                gravity = Gravity.CENTER
            }, FrameLayout.LayoutParams(-1, -1))
        }
        if (mime.startsWith("video/") || mime.startsWith("image/")) loadThumb(f.file, mime, thumb)
        row.addView(thumbBox, LinearLayout.LayoutParams(dp(56), dp(56)))

        val root = Environment.getExternalStorageDirectory().absolutePath
        val where = f.file.parent?.removePrefix(root)?.ifEmpty { "/" } ?: ""
        val sizeTxt = if (f.kind == KIND_EMPTY) "" else " · ${fmtSize(f.size)}"
        val hint = if (f.kind == KIND_BIG) "\nToque para abrir" else ""
        row.addView(textBlock(f.file.name, "${f.kind}$sizeTxt\nem $where$hint"), LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(Button(this).apply {
            text = "Apagar"
            setOnClickListener { confirmDelete(listOf(f)) }
        })
        val lp = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
        listBox.addView(row, lp)
    }

    private fun mimeOf(f: File): String {
        val ext = f.extension.lowercase(Locale.ROOT)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
    }

    @Suppress("DEPRECATION")
    private fun loadThumb(f: File, mime: String, iv: ImageView) {
        val key = f.absolutePath
        thumbs[key]?.let { iv.setImageBitmap(it); return }
        iv.tag = key
        val size = dp(56)
        thumbExecutor.execute {
            val bmp: Bitmap? = try {
                if (Build.VERSION.SDK_INT >= 29) {
                    if (mime.startsWith("video/")) ThumbnailUtils.createVideoThumbnail(f, Size(size, size), null)
                    else ThumbnailUtils.createImageThumbnail(f, Size(size, size), null)
                } else {
                    if (mime.startsWith("video/")) {
                        ThumbnailUtils.createVideoThumbnail(f.absolutePath, MediaStore.Video.Thumbnails.MINI_KIND)
                    } else {
                        val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
                        BitmapFactory.decodeFile(f.absolutePath, opts)
                    }
                }
            } catch (e: Exception) {
                null
            }
            if (bmp != null) {
                mainHandler.post {
                    thumbs[key] = bmp
                    if (iv.tag == key) iv.setImageBitmap(bmp)
                }
            }
        }
    }

    private fun openFile(f: FoundFile) {
        when (f.kind) {
            KIND_EMPTY -> {
                Toast.makeText(this, "Pasta vazia: não tem nada dentro.", Toast.LENGTH_SHORT).show()
                return
            }
            KIND_APK -> {
                Toast.makeText(this, "É um instalador de app. Se o app já está instalado, pode apagar.", Toast.LENGTH_LONG).show()
                return
            }
        }
        val mime = mimeOf(f.file)
        val mediaUri = mediaUriOf(f.file, mime)
        val uri = if (mediaUri != null) {
            mediaUri
        } else {
            // Arquivo fora da galeria: libera abrir pelo caminho direto
            StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().build())
            Uri.fromFile(f.file)
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "Nenhum app do celular consegue abrir este arquivo.", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Não consegui abrir: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    // Procura o arquivo na galeria do Android para abrir do jeito "oficial"
    @Suppress("DEPRECATION")
    private fun mediaUriOf(f: File, mime: String): Uri? {
        val base = when {
            mime.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            mime.startsWith("image/") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            mime.startsWith("audio/") -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            else -> MediaStore.Files.getContentUri("external")
        }
        return try {
            contentResolver.query(
                base, arrayOf(BaseColumns._ID),
                "${MediaStore.MediaColumns.DATA}=?", arrayOf(f.absolutePath), null
            )?.use { c ->
                if (c.moveToFirst()) ContentUris.withAppendedId(base, c.getLong(0)) else null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun textBlock(title: String, detail: String): LinearLayout {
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
        return texts
    }

    private fun fmtDur(ms: Long): String {
        val min = ms / 60_000
        val h = min / 60
        val m = min % 60
        return if (h > 0) "${h}h ${m}min" else "${m}min"
    }

    private fun fmtSize(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024) String.format(Locale("pt", "BR"), "%.1f GB", mb / 1024)
        else String.format(Locale("pt", "BR"), "%.0f MB", mb)
    }

    // ---------- Dados de uso ----------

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
        val ssm = getSystemService(STORAGE_STATS_SERVICE) as StorageStatsManager
        val now = System.currentTimeMillis()
        val week = usm.queryAndAggregateUsageStats(now - 7 * day, now)
        val longTerm = usm.queryAndAggregateUsageStats(now - 730 * day, now)

        return packages.mapNotNull { pkg ->
            try {
                val info = pm.getApplicationInfo(pkg, 0)
                val pkgInfo = pm.getPackageInfo(pkg, 0)
                val w = week[pkg]
                val l = longTerm[pkg]
                val cacheBytes = try {
                    ssm.queryStatsForPackage(StorageManager.UUID_DEFAULT, pkg, Process.myUserHandle()).cacheBytes
                } catch (e: Exception) {
                    0L
                }
                AppItem(
                    pkg = pkg,
                    label = pm.getApplicationLabel(info).toString(),
                    icon = try { pm.getApplicationIcon(info) } catch (e: Exception) { null },
                    isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                    screenMs = screenTime(w),
                    backgroundMs = backgroundTime(w),
                    lastUsed = maxOf(lastVisible(w), lastVisible(l)),
                    installed = pkgInfo.firstInstallTime,
                    cacheBytes = cacheBytes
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

    // ---------- Arquivos ----------

    private fun hasFileAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestFileAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
                )
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            requestPermissions(
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 1
            )
        }
    }

    private fun startScan() {
        scanning = true
        render()
        executor.execute {
            val result = try { scanFiles() } catch (e: Exception) { mutableListOf() }
            mainHandler.post {
                foundFiles = result
                scanning = false
                if (mode == 2) render()
            }
        }
    }

    private fun scanFiles(): MutableList<FoundFile> {
        val root = Environment.getExternalStorageDirectory()
        val found = mutableListOf<FoundFile>()
        val bigLimit = 100L * 1024 * 1024 // 100 MB

        fun walk(dir: File, depth: Int) {
            if (depth > 10) return
            val children = dir.listFiles() ?: return
            if (children.isEmpty() && depth > 0) {
                found.add(FoundFile(dir, KIND_EMPTY, 0))
                return
            }
            for (f in children) {
                if (f.isDirectory) {
                    // Pula a pasta Android (dados de apps) e pastas ocultas, por segurança
                    if (depth == 0 && f.name == "Android") continue
                    if (f.name.startsWith(".")) continue
                    walk(f, depth + 1)
                } else {
                    val len = f.length()
                    when {
                        f.name.endsWith(".apk", ignoreCase = true) -> found.add(FoundFile(f, KIND_APK, len))
                        len >= bigLimit -> found.add(FoundFile(f, KIND_BIG, len))
                    }
                }
            }
        }

        walk(root, 0)
        found.sortByDescending { it.size }
        return found
    }

    private fun confirmDelete(files: List<FoundFile>) {
        val msg = if (files.size == 1) {
            "Apagar \"${files[0].file.name}\"? Isso não pode ser desfeito."
        } else {
            "Apagar ${files.size} arquivos (${fmtSize(files.sumOf { it.size })})? Isso não pode ser desfeito."
        }
        AlertDialog.Builder(this)
            .setTitle("Confirmar")
            .setMessage(msg)
            .setPositiveButton("Apagar") { _, _ -> deleteFiles(files) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun deleteFiles(files: List<FoundFile>) {
        var ok = 0
        var freed = 0L
        files.forEach {
            if (it.file.delete()) {
                ok++
                freed += it.size
                foundFiles?.remove(it)
            }
        }
        val fail = files.size - ok
        val txt = "Apagados: $ok (${fmtSize(freed)} liberados)" + if (fail > 0) " · $fail não puderam ser apagados" else ""
        Toast.makeText(this, txt, Toast.LENGTH_LONG).show()
        render()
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

    companion object {
        private const val KIND_APK = "APK de instalação"
        private const val KIND_BIG = "Arquivo grande"
        private const val KIND_EMPTY = "Pasta vazia"
    }
}
