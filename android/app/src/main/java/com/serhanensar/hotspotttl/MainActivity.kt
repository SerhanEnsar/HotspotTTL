package com.serhanensar.hotspotttl

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private class Palette(dark: Boolean) {
        val background = if (dark) 0xFF1C1C1E.toInt() else 0xFFF2F2F7.toInt()
        val card = if (dark) 0xFF2C2C2E.toInt() else 0xFFFFFFFF.toInt()
        val text = if (dark) 0xFFF2F2F7.toInt() else 0xFF1C1C1E.toInt()
        val secondary = if (dark) 0xFF98989D.toInt() else 0xFF6E6E73.toInt()
        val green = if (dark) 0xFF30D158.toInt() else 0xFF28A745.toInt()
        val red = if (dark) 0xFFFF453A.toInt() else 0xFFFF3B30.toInt()
        val neutral = if (dark) 0xFF3A3A3C.toInt() else 0xFFE5E5EA.toInt()
    }

    private lateinit var c: Palette
    private lateinit var icon: ImageView
    private lateinit var subtitle: TextView
    private lateinit var toggle: TextView
    private lateinit var testButton: TextView
    private lateinit var testResult: TextView
    private lateinit var clientTab: TextView
    private lateinit var shareTab: TextView
    private lateinit var clientSection: View
    private lateinit var shareSection: View
    private lateinit var shareToggle: TextView
    private val values = mutableMapOf<String, TextView>()

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        c = Palette(dark)
        window.decorView.setBackgroundColor(c.background)
        if (!dark && Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.setSystemBarsAppearance(
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            )
        }
        setContentView(buildUi())
        if (intent.getBooleanExtra(EXTRA_START, false)) requestStart()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_START, false) && !TtlVpnService.isRunning) requestStart()
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    @Deprecated("Activity sonucu için platform API'si")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_VPN && resultCode == RESULT_OK) {
            TtlVpnService.start(this)
            handler.postDelayed({ render() }, 300)
        }
    }

    private fun requestStart() {
        val prepare = VpnService.prepare(this)
        @Suppress("DEPRECATION")
        if (prepare != null) startActivityForResult(prepare, REQUEST_VPN)
        else TtlVpnService.start(this)
        handler.postDelayed({ render() }, 300)
    }

    private fun onToggle() {
        if (TtlVpnService.isRunning) TtlVpnService.stop(this) else requestStart()
        handler.postDelayed({ render() }, 300)
    }

    private fun onShareToggle() {
        if (ProxyService.running != null) {
            ProxyService.stop(this)
        } else {
            // İzin verilmese de proxy çalışır, yalnızca bildirimi görünmez
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
            ProxyService.start(this)
        }
        handler.postDelayed({ render() }, 300)
    }

    private fun selectTab(share: Boolean) {
        getPreferences(MODE_PRIVATE).edit().putBoolean(PREF_SHARE_TAB, share).apply()
        clientSection.visibility = if (share) View.GONE else View.VISIBLE
        shareSection.visibility = if (share) View.VISIBLE else View.GONE
        listOf(clientTab to !share, shareTab to share).forEach { (tab, selected) ->
            tab.background = if (selected) rounded(c.card, 9f) else null
            tab.setTextColor(if (selected) c.text else c.secondary)
            tab.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
    }

    private fun onTest() {
        testButton.isEnabled = false
        testButton.text = "Test ediliyor…"
        testResult.visibility = View.VISIBLE
        testResult.text = "Bağlanılıyor…"
        thread {
            val result = SelfTest.run()
            runOnUiThread {
                testResult.text = result
                testButton.text = "Test Et"
                testButton.isEnabled = true
            }
        }
    }

    private fun render() {
        val vpn = TtlVpnService.instance
        val on = vpn != null
        val proxy = ProxyService.running
        icon.imageTintList = ColorStateList.valueOf(if (on || proxy != null) c.green else c.secondary)
        subtitle.text = when {
            on -> "Aktif: TTL ${TtlSocket.TTL}, IPv4 + IPv6"
            proxy != null -> "Aktif: paylaşım modu"
            ProxyService.lastError != null -> "Kapalı: ${ProxyService.lastError}"
            TtlVpnService.lastError != null -> "Kapalı: ${TtlVpnService.lastError}"
            else -> "Kapalı"
        }
        toggle.text = if (on) "Kapat" else "Aç"
        toggle.background = rounded(if (on) c.red else c.green, 14f)

        fun set(key: String, text: String, highlight: Boolean = false) {
            values[key]?.apply {
                this.text = text
                setTextColor(if (highlight) c.green else c.text)
                typeface = if (highlight) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
        }
        if (vpn != null) {
            set("ttl", "${TtlSocket.TTL}", highlight = true)
            set("tcp", "${vpn.tcpCount}")
            set("udp", "${vpn.udpCount}")
            set("up", formatBytes(vpn.stats.bytesUp.get()))
            set("down", formatBytes(vpn.stats.bytesDown.get()))
            set("dns", vpn.currentDns?.hostAddress ?: "—")
        } else {
            set("ttl", "64 (varsayılan)")
            listOf("tcp", "udp", "up", "down", "dns").forEach { set(it, "—") }
        }

        shareToggle.text = if (proxy != null) "Paylaşımı Kapat" else "Paylaşımı Aç"
        shareToggle.background = rounded(if (proxy != null) c.red else c.green, 14f)
        if (proxy != null) {
            val addresses = ProxyService.hotspotAddresses(this).mapNotNull { it.hostAddress }
            set("p_server", addresses.joinToString("\n").ifEmpty { "hotspot kapalı" }, highlight = addresses.isNotEmpty())
            set("p_port", "${ProxyService.PORT}", highlight = addresses.isNotEmpty())
            set("p_count", "${proxy.connectionCount}")
            set("p_up", formatBytes(proxy.bytesUp.get()))
            set("p_down", formatBytes(proxy.bytesDown.get()))
        } else {
            listOf("p_server", "p_port", "p_count", "p_up", "p_down").forEach { set(it, "—") }
        }
    }

    // ---- arayüz ----

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        icon = ImageView(this).apply { setImageResource(R.drawable.ic_antenna) }
        header.addView(icon, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(14) })
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(label("Hotspot TTL", 24f, c.text, bold = true))
        subtitle = label("Kapalı", 14f, c.secondary)
        titles.addView(subtitle)
        header.addView(titles)
        root.addView(header, matchWidth(bottom = 18))

        // Bu telefonun rolü: hotspot'a bağlanan (VPN) ya da hotspot'u paylaşan (proxy)
        clientTab = tab("Bağlanan") { selectTab(share = false) }
        shareTab = tab("Paylaşan") { selectTab(share = true) }
        root.addView(
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = rounded(c.neutral, 11f)
                setPadding(dp(3), dp(3), dp(3), dp(3))
                listOf(clientTab, shareTab).forEach { addView(it, LinearLayout.LayoutParams(0, dp(38), 1f)) }
            },
            matchWidth(bottom = 18),
        )
        clientSection = buildClientSection()
        shareSection = buildShareSection()
        root.addView(clientSection, matchWidth())
        root.addView(shareSection, matchWidth())
        selectTab(getPreferences(MODE_PRIVATE).getBoolean(PREF_SHARE_TAB, false))

        val scroll = ScrollView(this).apply {
            addView(root)
            clipToPadding = false
        }
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        return scroll
    }

    private fun buildShareSection(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        shareToggle = bigButton("Paylaşımı Aç") { onShareToggle() }
        root.addView(shareToggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(58)).apply { bottomMargin = dp(18) })
        root.addView(
            valueCard(
                "p_server" to "Sunucu",
                "p_port" to "Port",
                "p_count" to "Bağlantı",
                "p_up" to "Gönderilen",
                "p_down" to "Alınan",
            ),
            matchWidth(bottom = 18),
        )
        root.addView(
            label(
                "1. Bu telefonun hotspot'unu ve Paylaşımı Aç'ı aç.\n" +
                    "2. iPhone'da: Ayarlar → Wi-Fi → bu ağın yanındaki (i) → Proxy'yi Ayarla → Elle. " +
                    "Yukarıdaki sunucu ve portu yaz, kaydet.\n" +
                    "3. Denemek için Safari'de http://sunucu:port adresini aç.\n\n" +
                    "Bağlantıları bu telefon kendisi açar, operatör telefonun kendi trafiğini görür. " +
                    "Proxy ayarını kullanmayan uygulamalar (bazı oyunlar, aramalar) bu yoldan geçmez.\n\n" +
                    "Hotspot'u kapatıp açınca sunucu adresi değişebilir. Paylaşım kapalıyken iPhone'daki " +
                    "proxy ayarını da kapat, yoksa bu ağda internete çıkamaz.",
                13f, c.secondary,
            ),
            matchWidth(),
        )
        return root
    }

    private fun buildClientSection(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        toggle = bigButton("Aç") { onToggle() }
        root.addView(toggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(58)).apply { bottomMargin = dp(18) })
        root.addView(
            valueCard(
                "ttl" to "Giden TTL",
                "tcp" to "TCP bağlantı",
                "udp" to "UDP oturum",
                "up" to "Gönderilen",
                "down" to "Alınan",
                "dns" to "DNS",
            ),
            matchWidth(bottom = 18),
        )

        testButton = label("Test Et", 17f, c.text).apply {
            gravity = Gravity.CENTER
            background = rounded(c.neutral, 12f)
            setOnClickListener { onTest() }
        }
        root.addView(testButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(50)).apply { bottomMargin = dp(12) })

        testResult = label("", 14f, c.text).apply {
            typeface = Typeface.MONOSPACE
            background = rounded(c.card, 12f)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setTextIsSelectable(true)
            visibility = View.GONE
        }
        root.addView(testResult, matchWidth(bottom = 18))

        root.addView(
            label(
                "1. Diğer telefonun hotspot'una bağlan.\n" +
                    "2. Aç'a bas. İlk seferde Android VPN izni ister.\n" +
                    "3. Hızlı ayarlara \"Hotspot TTL\" kutucuğunu ekleyebilirsin.\n\n" +
                    "Trafik hiçbir sunucuya gitmez. Bağlantılar telefonun içinde TTL 65 ile yeniden açılır, " +
                    "hotspot'tan çıkarken 64 olur. Ping (ICMP) bu yoldan geçmez.",
                13f, c.secondary,
            ),
            matchWidth(),
        )
        return root
    }

    private fun tab(text: String, onClick: () -> Unit) = label(text, 15f, c.secondary).apply {
        gravity = Gravity.CENTER
        setOnClickListener { onClick() }
    }

    private fun bigButton(text: String, onClick: () -> Unit) = label(text, 19f, 0xFFFFFFFF.toInt(), bold = true).apply {
        gravity = Gravity.CENTER
        setOnClickListener { onClick() }
    }

    /** Anahtar → başlık satırları; değerler [values] üzerinden güncellenir. */
    private fun valueCard(vararg rows: Pair<String, String>) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(c.card, 14f)
        setPadding(dp(18), dp(10), dp(18), dp(10))
        rows.forEach { (key, title) ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(7), 0, dp(7))
            }
            row.addView(label(title, 16f, c.secondary), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val value = label("—", 16f, c.text).apply { gravity = Gravity.END }
            values[key] = value
            row.addView(value)
            addView(row)
        }
    }

    private fun label(text: String, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun rounded(color: Int, radiusDp: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusDp * resources.displayMetrics.density
    }

    private fun matchWidth(bottom: Int = 0) =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(bottom)
        }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun formatBytes(b: Long): String = when {
        b >= 1L shl 30 -> "%.2f GB".format(b / (1L shl 30).toDouble())
        b >= 1L shl 20 -> "%.1f MB".format(b / (1L shl 20).toDouble())
        b >= 1L shl 10 -> "%.0f KB".format(b / (1L shl 10).toDouble())
        else -> "$b B"
    }

    companion object {
        const val EXTRA_START = "start"
        private const val REQUEST_VPN = 1
        private const val REQUEST_NOTIFICATIONS = 2
        private const val PREF_SHARE_TAB = "share_tab"
    }
}
