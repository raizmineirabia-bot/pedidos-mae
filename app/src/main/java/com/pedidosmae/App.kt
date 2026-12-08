package com.pedidosmae

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

// ---------- utilidades ----------

fun norm(s: String): String =
    Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase()

fun money(v: Double): String = "R\$ " + String.format(Locale.US, "%.2f", v).replace('.', ',')

object AppState {
    @Volatile var waiting: String? = null
}

data class Order(
    val origin: String, val num: String, val client: String, val value: Double,
    val prepMin: Int, val cutlery: String, val day: String, val time: String
)

// ---------- armazenamento ----------

object Store {
    private lateinit var p: SharedPreferences

    fun init(c: Context) {
        if (!::p.isInitialized) p = c.applicationContext.getSharedPreferences("pm", Context.MODE_PRIVATE)
    }

    var printerAddr: String?
        get() = p.getString("addr", null)
        set(v) { p.edit().putString("addr", v).apply() }
    var printerName: String?
        get() = p.getString("pname", null)
        set(v) { p.edit().putString("pname", v).apply() }
    var cols: Int
        get() = p.getInt("cols", 32)
        set(v) { p.edit().putInt("cols", v).apply() }
    var rawText: Boolean
        get() = p.getBoolean("raw", true)
        set(v) { p.edit().putBoolean("raw", v).apply() }

    fun originOf(pkg: String): String? = p.getString("map_$pkg", null)
    fun setOrigin(pkg: String, o: String?) {
        val e = p.edit()
        if (o == null) e.remove("map_$pkg") else e.putString("map_$pkg", o)
        e.apply()
    }
    fun mapped(): Map<String, String> =
        p.all.filterKeys { it.startsWith("map_") }.map { it.key.removePrefix("map_") to it.value.toString() }.toMap()

    fun seen(): List<Pair<String, String>> {
        val a = JSONArray(p.getString("seen", "[]"))
        return (0 until a.length()).map { val s = a.getString(it); s.substringBefore("|") to s.substringAfter("|") }
    }
    fun addSeen(pkg: String, label: String) {
        if (seen().any { it.first == pkg }) return
        val a = JSONArray(p.getString("seen", "[]"))
        a.put("$pkg|$label")
        p.edit().putString("seen", a.toString()).apply()
    }

    // o "dia" vira às 5h da manhã, porque o movimento é à noite
    fun day(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(System.currentTimeMillis() - 5 * 3600_000L))
    fun hhmm(): String = SimpleDateFormat("HH:mm", Locale.US).format(Date())

    fun orders(): List<Order> {
        val a = JSONArray(p.getString("orders", "[]"))
        return (0 until a.length()).map {
            val j = a.getJSONObject(it)
            Order(j.getString("o"), j.getString("n"), j.getString("c"), j.getDouble("v"),
                j.getInt("m"), j.getString("t"), j.getString("d"), j.getString("h"))
        }
    }
    private fun saveAll(list: List<Order>) {
        val a = JSONArray()
        list.takeLast(300).forEach {
            a.put(JSONObject().put("o", it.origin).put("n", it.num).put("c", it.client).put("v", it.value)
                .put("m", it.prepMin).put("t", it.cutlery).put("d", it.day).put("h", it.time))
        }
        p.edit().putString("orders", a.toString()).apply()
    }
    fun saveOrder(o: Order) {
        val list = orders().filterNot { o.num.isNotEmpty() && it.day == o.day && it.origin == o.origin && it.num == o.num }
        saveAll(list + o)
    }
    fun today(): List<Order> = orders().filter { it.day == day() }
    fun clearToday() = saveAll(orders().filter { it.day != day() })
}

// ---------- voz ----------

object Voice {
    private var tts: TextToSpeech? = null
    private var ready = false

    fun init(c: Context) {
        if (tts != null) return
        tts = TextToSpeech(c.applicationContext) { st ->
            if (st == TextToSpeech.SUCCESS) {
                tts?.language = Locale("pt", "BR")
                ready = true
            }
        }
    }
    fun say(t: String) {
        if (!ready) return
        val b = Bundle()
        b.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_ALARM)
        tts?.speak(t, TextToSpeech.QUEUE_FLUSH, b, "pm")
    }
    fun spoken(o: String) = when (o) {
        "KEETA" -> "da Kita"
        "99" -> "do noventa e nove"
        else -> "do i Food"
    }
}

// ---------- impressora (ESC/POS por Bluetooth) ----------

class Esc(private val cols: Int) {
    private val out = ByteArrayOutputStream()

    init { out.write(byteArrayOf(0x1B, 0x40)) }

    private fun ascii(s: String) =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").filter { it.code in 32..126 }

    private fun wrap(s: String, w: Int): List<String> {
        val res = ArrayList<String>()
        var cur = ""
        for (word in s.split(" ")) {
            var wd = word
            while (wd.length > w) {
                if (cur.isNotEmpty()) { res.add(cur); cur = "" }
                res.add(wd.take(w)); wd = wd.drop(w)
            }
            if (cur.isEmpty()) cur = wd
            else if (cur.length + 1 + wd.length <= w) cur += " $wd"
            else { res.add(cur); cur = wd }
        }
        if (cur.isNotEmpty() || res.isEmpty()) res.add(cur)
        return res
    }

    fun line(text: String, scale: Int = 1, bold: Boolean = false, center: Boolean = false) {
        val size = if (scale == 2) 0x11 else 0x00
        out.write(byteArrayOf(0x1D, 0x21, size.toByte()))
        out.write(byteArrayOf(0x1B, 0x45, (if (bold) 1 else 0).toByte()))
        out.write(byteArrayOf(0x1B, 0x61, (if (center) 1 else 0).toByte()))
        for (l in wrap(ascii(text), cols / scale)) {
            out.write(l.toByteArray(Charsets.US_ASCII)); out.write(10)
        }
        out.write(byteArrayOf(0x1D, 0x21, 0x00))
        out.write(byteArrayOf(0x1B, 0x45, 0x00))
        out.write(byteArrayOf(0x1B, 0x61, 0x00))
    }
    fun sep() = line("-".repeat(cols))
    fun feed(n: Int) { repeat(n) { out.write(10) } }
    fun bytes(): ByteArray = out.toByteArray()
}

object Printer {
    private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    /** devolve null se deu certo, ou a mensagem de erro */
    fun print(ctx: Context, data: ByteArray): String? {
        val addr = Store.printerAddr ?: return "Escolha a impressora no app primeiro"
        return try {
            val bm = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            val ad = bm.adapter
            val dev = ad.getRemoteDevice(addr)
            val s = dev.createRfcommSocketToServiceRecord(SPP)
            ad.cancelDiscovery()
            s.connect()
            s.outputStream.write(data)
            s.outputStream.flush()
            Thread.sleep(900)
            s.close()
            null
        } catch (e: SecurityException) {
            "Sem permissão de Bluetooth"
        } catch (e: Exception) {
            "Impressora não respondeu: ${e.message}"
        }
    }
}

// ---------- leitura do pedido na tela ----------

object ScreenReader {
    fun read(root: AccessibilityNodeInfo): List<String> {
        val items = ArrayList<Triple<Int, Int, String>>()
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null) return
            val t = (n.text ?: n.contentDescription)?.toString()?.trim()
            if (!t.isNullOrEmpty() && n.isVisibleToUser) {
                val r = Rect()
                n.getBoundsInScreen(r)
                items.add(Triple(r.top, r.left, t))
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        return items.sortedWith(compareBy<Triple<Int, Int, String>>({ it.first / 12 }, { it.second }))
            .flatMap { it.third.split("\n") }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }
}

object Parser {
    private val money = Regex("R\\$\\s*([0-9]{1,3}(?:\\.[0-9]{3})*,[0-9]{2}|[0-9]+,[0-9]{2})")
    private val hi = Regex("caldo|marmit|\\bml\\b|\\d ?ml|pequen|medio|grande|acompanh|adicion|torresmo|tamanho|observ|\\+|^\\d+ ?x")
    private val skip = Regex("aceit|recus|rejeit|endereco|\\brua\\b|avenida|\\bcep\\b|telefone|pagamento|entregador|cancel|ajuda|voltar|taxa|total|receb|repasse|prepar|talher|pedido")

    fun parse(origin: String, lines: List<String>): Order {
        val n = lines.map { norm(it) }

        var num = ""
        for (l in lines) {
            val m = Regex("(?i)pedido\\D{0,6}(\\d{2,})").find(l) ?: Regex("#\\s?(\\d{2,})").find(l)
            if (m != null) { num = m.groupValues[1]; break }
        }

        var client = ""
        for (i in lines.indices) {
            val m = Regex("(?i)^(nome do cliente|cliente|nome)\\s*[:\\-]\\s*(.+)$").find(lines[i])
            if (m != null) { client = m.groupValues[2].trim(); break }
            if (Regex("^(nome do cliente|cliente|nome):?$").matches(n[i].trim()) && i + 1 < lines.size) {
                client = lines[i + 1]; break
            }
        }

        var cut = ""
        for (i in n.indices) {
            if (n[i].contains("talher")) {
                val t = if (n[i].length < 20) n[i] + " " + (n.getOrNull(i + 1) ?: "") else n[i]
                cut = if (Regex("sem|nao|dispens").containsMatchIn(t)) "SEM TALHER" else "COM TALHER"
                break
            }
        }

        var prep = -1
        for (i in n.indices) {
            if (n[i].contains("prepar")) {
                val m = Regex("(\\d{1,3}) ?min").find(n[i] + " " + (n.getOrNull(i + 1) ?: ""))
                if (m != null) { prep = m.groupValues[1].toInt(); break }
            }
        }

        var value = -1.0
        for (i in n.indices) {
            if (Regex("receb|repasse|liquido|voce ganha|seu ganho").containsMatchIn(n[i])) {
                val m = money.find(lines[i]) ?: money.find(lines.getOrElse(i + 1) { "" })
                if (m != null) { value = m.groupValues[1].replace(".", "").replace(",", ".").toDouble(); break }
            }
        }
        return Order(origin, num, client, value, prep, cut, Store.day(), Store.hhmm())
    }

    fun items(lines: List<String>): List<String> =
        lines.filter { val x = norm(it); hi.containsMatchIn(x) && !skip.containsMatchIn(x) }
}

object Comanda {
    fun build(o: Order, lines: List<String>): ByteArray {
        val e = Esc(Store.cols)
        e.line(o.origin, 2, true, true)
        e.sep()
        if (o.num.isNotEmpty()) e.line("PEDIDO #" + o.num, 2, true)
        if (o.client.isNotEmpty()) e.line("CLIENTE: " + o.client.uppercase(), 1, true)
        e.line(if (o.cutlery.isEmpty()) "TALHER: NAO INFORMADO" else o.cutlery, 2, true)
        if (o.prepMin > 0) {
            val c = Calendar.getInstance()
            c.add(Calendar.MINUTE, o.prepMin)
            e.line("PREPARO: ${o.prepMin} MIN", 2, true)
            e.line("PRONTO ATE " + SimpleDateFormat("HH:mm", Locale.US).format(c.time), 2, true)
        }
        e.sep()
        val items = Parser.items(lines)
        if (items.isEmpty()) e.line("ITENS NAO IDENTIFICADOS - VEJA O TEXTO ABAIXO", 1, true)
        for (s in items) { e.line(s.uppercase(), 2, true); e.line("") }
        if (o.value >= 0) { e.sep(); e.line("VOCE RECEBE: " + money(o.value), 2, true) }
        if (Store.rawText || items.isEmpty()) {
            e.sep()
            e.line("--- TEXTO DA TELA ---", 1, false, true)
            lines.take(60).forEach { e.line(it) }
        }
        e.sep()
        e.line("Impresso " + Store.hhmm(), 1, false, true)
        e.feed(4)
        return e.bytes()
    }

    fun fechamento(list: List<Order>): ByteArray {
        val e = Esc(Store.cols)
        e.line("FECHAMENTO DO DIA", 2, true, true)
        e.line(Store.day(), 1, false, true)
        e.sep()
        for (o in listOf("KEETA", "99", "IFOOD")) {
            val l = list.filter { it.origin == o }
            if (l.isNotEmpty()) e.line("$o: ${l.size} pedidos  " + money(l.filter { it.value >= 0 }.sumOf { it.value }), 1, true)
        }
        e.sep()
        e.line("TOTAL A RECEBER (aprox.)", 1, true)
        e.line(money(list.filter { it.value >= 0 }.sumOf { it.value }), 2, true)
        val sem = list.count { it.value < 0 }
        if (sem > 0) e.line("$sem pedido(s) sem valor lido", 1)
        e.feed(4)
        return e.bytes()
    }
}

// ---------- aviso por voz quando chega pedido ----------

class OrderNotificationListener : NotificationListenerService() {
    private val h = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Voice.init(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        if (pkg == packageName) return
        val e = sbn.notification.extras
        val text = (e.getCharSequence(Notification.EXTRA_TITLE) ?: "").toString() + " " +
            (e.getCharSequence(Notification.EXTRA_TEXT) ?: "").toString()
        val isOrder = norm(text).contains("pedido")

        var origin = Store.originOf(pkg)
        if (origin == null) {
            val label = try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
            } catch (x: Exception) { pkg }
            val l = (label + " " + pkg).lowercase()
            origin = when {
                "keeta" in l -> "KEETA"
                "99" in l -> "99"
                "ifood" in l -> "IFOOD"
                else -> null
            }
            if (origin != null) Store.setOrigin(pkg, origin)
            else { if (isOrder) Store.addSeen(pkg, label); return }
        }
        if (isOrder && origin != null) announce(origin)
    }

    private fun announce(origin: String) {
        AppState.waiting = origin
        var count = 0
        val r = object : Runnable {
            override fun run() {
                if (AppState.waiting != origin || count >= 4) return
                Voice.say("Chegou um pedido " + Voice.spoken(origin))
                count++
                h.postDelayed(this, 12000)
            }
        }
        h.post(r)
    }
}

// ---------- botão flutuante de imprimir ----------

class OrderAccessibilityService : AccessibilityService() {
    private val h = Handler(Looper.getMainLooper())
    private var btn: Button? = null
    private lateinit var wm: WindowManager

    override fun onServiceConnected() {
        super.onServiceConnected()
        Store.init(this)
        Voice.init(this)
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        hideButton()
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = e.packageName?.toString() ?: return
        val origin = Store.originOf(pkg)
        if (origin != null) {
            if (AppState.waiting == origin) AppState.waiting = null
            showButton()
        } else if (pkg != packageName && !pkg.startsWith("com.android.systemui") &&
            !pkg.contains("inputmethod") && !pkg.contains("keyboard")) {
            hideButton()
        }
    }

    private fun showButton() {
        if (btn != null) return
        val d = resources.displayMetrics.density
        val b = Button(this)
        b.text = "IMPRIMIR\nPEDIDO"
        b.textSize = 20f
        b.setTextColor(Color.WHITE)
        b.setBackgroundColor(Color.parseColor("#1B8A3A"))
        b.setOnClickListener { doPrint() }
        val lp = WindowManager.LayoutParams(
            (150 * d).toInt(), (110 * d).toInt(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        try { wm.addView(b, lp); btn = b } catch (x: Exception) { }
    }

    private fun hideButton() {
        btn?.let { try { wm.removeView(it) } catch (x: Exception) { } }
        btn = null
    }

    private fun toast(t: String) = Toast.makeText(applicationContext, t, Toast.LENGTH_LONG).show()

    private fun doPrint() {
        val root = rootInActiveWindow
        if (root == null) { toast("Não consegui ler a tela"); return }
        val origin = Store.originOf(root.packageName?.toString() ?: "") ?: "PEDIDO"
        val lines = ScreenReader.read(root)
        toast("Imprimindo...")
        Thread {
            val order = Parser.parse(origin, lines)
            val err = Printer.print(this, Comanda.build(order, lines))
            h.post {
                if (err == null) {
                    Store.saveOrder(order)
                    Voice.say("Impresso")
                } else {
                    Voice.say("Erro na impressora")
                    toast(err)
                }
            }
        }.start()
    }
}

// ---------- tela principal ----------

class MainActivity : Activity() {
    private lateinit var root: LinearLayout

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.init(this)
        Voice.init(this)
        val sv = ScrollView(this)
        root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(32, 32, 32, 96)
        sv.addView(root)
        setContentView(sv)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun tv(t: String, size: Float = 16f, bold: Boolean = false): TextView {
        val v = TextView(this)
        v.text = t
        v.textSize = size
        if (bold) v.setTypeface(null, Typeface.BOLD)
        v.setPadding(0, 16, 0, 8)
        return v
    }

    private fun bt(t: String, f: () -> Unit): Button {
        val b = Button(this)
        b.text = t
        b.setOnClickListener { f() }
        return b
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun printAsync(data: ByteArray) {
        Thread {
            val err = Printer.print(this, data)
            runOnUiThread { toast(err ?: "Impresso") }
        }.start()
    }

    private fun render() {
        root.removeAllViews()
        root.addView(tv("Pedidos da Mãe", 26f, true))

        val notifOn = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
            ?.contains(packageName) == true
        val accOn = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.contains(packageName) == true

        root.addView(tv("1) Permissões", 20f, true))
        root.addView(tv((if (notifOn) "✔" else "✘") + " Aviso por voz (acesso às notificações)"))
        root.addView(bt("Abrir: acesso às notificações") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        root.addView(tv((if (accOn) "✔" else "✘") + " Botão flutuante de imprimir (acessibilidade)"))
        root.addView(bt("Abrir: acessibilidade") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(bt("Abrir: informações deste app (configurações restritas)") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:$packageName")))
        })

        root.addView(tv("2) Impressora", 20f, true))
        root.addView(tv("Escolhida: " + (Store.printerName ?: "nenhuma")))
        root.addView(bt("Escolher impressora (já pareada)") { choosePrinter() })
        root.addView(bt("Largura do papel: " + (if (Store.cols == 32) "58 mm" else "80 mm") + " (toque para trocar)") {
            Store.cols = if (Store.cols == 32) 48 else 32; render()
        })
        root.addView(bt("Imprimir texto completo da tela: " + (if (Store.rawText) "SIM" else "NÃO") + " (toque para trocar)") {
            Store.rawText = !Store.rawText; render()
        })
        root.addView(bt("Teste de comanda (pedido de exemplo)") {
            val sample = listOf("Pedido #4821", "Cliente: Maria Souza", "Caldo de mandioca 450 ml",
                "+ Torresmo (adicional)", "Marmita média", "Sem talher", "Tempo de preparo: 25 min",
                "Você recebe R$ 18,40")
            printAsync(Comanda.build(Parser.parse("KEETA", sample), sample))
        })
        root.addView(bt("Testar voz") { Voice.say("Chegou um pedido " + Voice.spoken("KEETA")) })

        root.addView(tv("3) Apps de delivery reconhecidos", 20f, true))
        val mapped = Store.mapped()
        mapped.forEach { (pkg, o) ->
            root.addView(tv("$o  ←  $pkg", 14f))
            root.addView(bt("Remover $o") { Store.setOrigin(pkg, null); render() })
        }
        val seen = Store.seen().filter { Store.originOf(it.first) == null }
        if (seen.isEmpty() && mapped.isEmpty()) {
            root.addView(tv("Nenhum ainda. Quando chegar o primeiro pedido, o app aparece aqui."))
        }
        seen.forEach { (pkg, label) ->
            root.addView(tv("$label ($pkg) é qual?", 14f))
            val row = LinearLayout(this)
            listOf("KEETA", "99", "IFOOD").forEach { o ->
                row.addView(bt(o) { Store.setOrigin(pkg, o); render() })
            }
            root.addView(row)
        }

        val td = Store.today()
        root.addView(tv("4) Caixa do dia (${td.size} pedidos)", 20f, true))
        td.forEach {
            root.addView(tv("${it.time} ${it.origin} #${it.num} ${it.client} — " +
                (if (it.value >= 0) money(it.value) else "valor não lido"), 14f))
        }
        root.addView(tv("Total a receber (aprox.): " + money(td.filter { it.value >= 0 }.sumOf { it.value }), 20f, true))
        root.addView(bt("Imprimir fechamento do dia") { printAsync(Comanda.fechamento(td)) })
        root.addView(bt("Apagar pedidos de hoje") {
            AlertDialog.Builder(this).setMessage("Apagar os pedidos de hoje do caixa?")
                .setPositiveButton("Apagar") { _, _ -> Store.clearToday(); render() }
                .setNegativeButton("Cancelar", null).show()
        })
    }

    private fun choosePrinter() {
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 1)
            return
        }
        val ad = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        val devs = try { ad?.bondedDevices?.toList() ?: emptyList() } catch (e: SecurityException) { emptyList() }
        if (devs.isEmpty()) {
            toast("Primeiro pareie a impressora nas configurações de Bluetooth")
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            return
        }
        AlertDialog.Builder(this).setTitle("Escolha a impressora")
            .setItems(devs.map { it.name ?: it.address }.toTypedArray()) { _, i ->
                Store.printerAddr = devs[i].address
                Store.printerName = devs[i].name ?: devs[i].address
                render()
            }.show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) choosePrinter()
    }
}
