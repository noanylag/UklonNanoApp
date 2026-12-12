package com.example.uklonnano

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.*
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {
    private val deviceStatusMap = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val customNamesMap = mutableMapOf<String, String>()

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var spinnerDevices: Spinner

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private val devices = mutableListOf<Pair<String, String>>()
    private lateinit var spinnerAdapter: ArrayAdapter<String>

    private fun copyUriToCacheWithRealName(uri: Uri): Uri {
        return try {
            var fileName = "upload_file.bin"
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1 && cursor.moveToFirst()) {
                    fileName = cursor.getString(nameIndex) ?: fileName
                }
            }

            val tempFile = java.io.File(cacheDir, fileName)
            contentResolver.openInputStream(uri)?.use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            androidx.core.content.FileProvider.getUriForFile(
                this,
                "${packageName}.fileprovider",
                tempFile
            )
        } catch (_: Exception) {
            uri
        }

    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        val uri = if (result.resultCode == RESULT_OK && data != null) {
            data.data ?: data.clipData?.getItemAt(0)?.uri
        } else {
            null
        }

        if (uri != null) {
            try {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes != null && bytes.isNotEmpty()) {
                    val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                    webView.evaluateJavascript("window._injectedFileBase64 = '$b64';", null)
                }
            } catch (_: Exception) {}
        }

        val results: Array<Uri>? = if (uri != null) arrayOf(uri) else null
        try {
            filePathCallback?.onReceiveValue(results)
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            filePathCallback = null
        }
    }





    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        progressBar = findViewById(R.id.progressBar)
        spinnerDevices = findViewById(R.id.spinnerDevices)

        loadDevicesList()
        setupSpinner()
        checkDevicesAvailability()

        spinnerDevices.setOnTouchListener { _, event ->
            if (event.action == android.view.MotionEvent.ACTION_DOWN) {
                checkDevicesAvailability()
            }
            false
        }

        findViewById<Button>(R.id.btnManageIp).setOnClickListener { showManageDialog() }
        findViewById<Button>(R.id.btnReload).setOnClickListener {
            checkDevicesAvailability()
            loadCurrentDevice()
        }
        findViewById<Button>(R.id.btnResetZoom).setOnClickListener { resetPageZoom() }

        setupWebView()
        setupBackNavigation()
        loadCurrentDevice()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val topBar = findViewById<View>(R.id.topBar)
        val controller = WindowCompat.getInsetsController(window, window.decorView)

        if (newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            topBar.visibility = View.GONE

            val currentTitle = webView.title.orEmpty()
            val selectedName = spinnerDevices.selectedItem?.toString().orEmpty()
            val isLoggerPage = currentTitle.contains("Loger", ignoreCase = true) ||
                    currentTitle.contains("Unloger", ignoreCase = true) ||
                    selectedName.contains("Loger", ignoreCase = true)

            // Скрываем системные панели ТОЛЬКО на графике логгера, чтобы не ломать клавиатуру в настройках UklonNano
            if (isLoggerPage) {
                controller.hide(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }


            val enterLandscapeJs = """
                (function() {
                    var pageText = (document.title || '') + ' ' + (document.body ? document.body.innerText.slice(0, 600) : '');
                    if (!/Loger|Unloger|Автообновление графика|Стереть лог/i.test(pageText)) return;

                                      window._uklonIsLandscape = true;
                    var padStyle = document.getElementById('uklon-left-pad');
                    if (padStyle) padStyle.remove();

                    document.body.style.removeProperty('left');
                    document.body.style.removeProperty('width');
                    document.body.style.removeProperty('position');

                    var canvases = Array.from(document.querySelectorAll('canvas'));
                    if (canvases.length === 0) return;

                    var mainCanvas = canvases.reduce(function(a, b) {
                        return (a.width * a.height > b.width * b.height) ? a : b;
                    });

                    var dyBox = (mainCanvas.parentElement && mainCanvas.parentElement.parentElement)
                        ? mainCanvas.parentElement.parentElement
                        : mainCanvas.parentElement;
                    if (!dyBox) return;

                                    // Запоминаем исходные портретные размеры графика ДО первого поворота
                    if (!window._uklonPortraitW) {
                        var pw = dyBox.offsetWidth;
                        var ph = Math.max(dyBox.offsetHeight, Math.round(pw * 1.93));
                        window._uklonPortraitW = pw;
                        window._uklonPortraitH = ph;
                        window._uklonPageW = Math.max(document.documentElement.scrollWidth, document.body.scrollWidth, 980);
                    }





                    // Удаляем временный viewport, если он был поставлен при прошлом возврате
                    var oldMeta = document.getElementById('uklon-vp-fix');
                    if (oldMeta) oldMeta.remove();

                    var cr = dyBox.getBoundingClientRect();

                    ['#uploader', '#tree'].forEach(function(sel) {
                        var el = document.querySelector(sel);
                        if (el && !el.contains(dyBox)) {
                            el.setAttribute('data-uklon-hidden', '1');
                            el.style.setProperty('display', 'none', 'important');
                        }
                    });

                    document.querySelectorAll('div, td, th, table, ul, nav, aside, header').forEach(function(el) {
                        if (el === dyBox || el.contains(dyBox) || dyBox.contains(el)) return;
                        var er = el.getBoundingClientRect();
                        if (er.width === 0 || er.height === 0) return;
                        if (er.right <= cr.left + 15 || er.bottom <= cr.top + 10) {
                            el.setAttribute('data-uklon-hidden', '1');
                            el.style.setProperty('display', 'none', 'important');
                        }
                    });

                    if (!document.body.hasAttribute('data-uklon-orig-style')) {
                        document.body.setAttribute('data-uklon-orig-style', document.body.getAttribute('style') || '');
                    }
                    document.body.style.setProperty('margin', '0', 'important');
                    document.body.style.setProperty('padding', '0', 'important');

                    var cur = dyBox.parentElement;
                    while (cur && cur !== document.body) {
                        if (!cur.hasAttribute('data-uklon-orig-style')) {
                            cur.setAttribute('data-uklon-orig-style', cur.getAttribute('style') || '');
                        }
                        cur.style.setProperty('left', '0', 'important');
                        cur.style.setProperty('top', '0', 'important');
                        cur.style.setProperty('margin-left', '0', 'important');
                        cur.style.setProperty('padding-left', '0', 'important');
                        cur.style.setProperty('width', '100vw', 'important');
                        cur.style.setProperty('max-width', '100vw', 'important');
                        cur = cur.parentElement;
                    }

                    setTimeout(function() {
                        var fullW = (document.documentElement.clientWidth || window.innerWidth) - 4;
                        var graphH = Math.max(200, Math.floor((document.documentElement.clientHeight || window.innerHeight) * 0.78));
                        dyBox.style.width = fullW + 'px';
                        dyBox.style.height = graphH + 'px';
                        window.scrollTo(0, 0);

                        for (var k in window) {
                            try {
                                if (window[k] && typeof window[k].resize === 'function' && typeof window[k].numRows === 'function') {
                                    window[k].resize(fullW, graphH);
                                }
                            } catch (e) {}
                        }
                    }, 180);

			
                })();
            """.trimIndent()


            webView.postDelayed({ webView.evaluateJavascript(enterLandscapeJs, null) }, 150)
            webView.postDelayed({ webView.evaluateJavascript("if (typeof fixUklonTable === 'function') fixUklonTable();", null) }, 250)


        } else {
            topBar.visibility = View.VISIBLE
            controller.show(WindowInsetsCompat.Type.systemBars())

            // 1. Возвращаем видимость проводника, сбрасываем стили и даём графику растянуться на 100% ширины колонки
            val exitLandscapeJs = """
                (function() {
                    var isLogerAny = Boolean(
                        document.getElementById('tree') ||
                        document.getElementById('uploader') ||
                        /Loger|Unloger|Автообновление графика|Стереть лог|MkFile/i.test(
                            (document.title || '') + ' ' + (document.body ? document.body.innerText.slice(0, 600) : '')
                        )
                    );
                    if (!isLogerAny) return;

                    window._uklonIsLandscape = false;


                    document.querySelectorAll('[data-uklon-hidden="1"]').forEach(function(el) {
                        el.style.removeProperty('display');
                        el.removeAttribute('data-uklon-hidden');
                    });

                    document.querySelectorAll('[data-uklon-orig-style]').forEach(function(el) {
                        var orig = el.getAttribute('data-uklon-orig-style');
                        if (orig) el.setAttribute('style', orig);
                        else el.removeAttribute('style');
                        el.removeAttribute('data-uklon-orig-style');
                    });

                    var meta = document.getElementById('uklon-vp-fix') || document.querySelector('meta[name="viewport"]');
                    if (!meta) {
                        meta = document.createElement('meta');
                        meta.id = 'uklon-vp-fix';
                        meta.name = 'viewport';
                        document.head.appendChild(meta);
                    }
                                 meta.content = 'width=' + (window._uklonPageW || 1100);
                    if (!document.getElementById('uklon-left-pad')) {
                        var padStyle = document.createElement('style');
                        padStyle.id = 'uklon-left-pad';
                        padStyle.textContent =
                            'body { margin-left: 6px !important; }' +
                            '#tree, #uploader { margin-left: 6px !important; }';
                        (document.head || document.documentElement).appendChild(padStyle);
                    }
                    window.scrollTo(0, 0);

                   
                    window.scrollTo(0, 0);

                    var canvases = Array.from(document.querySelectorAll('canvas'));
                    if (canvases.length > 0) {
                        var mainCanvas = canvases.reduce(function(a, b) {
                            return (a.width * a.height > b.width * b.height) ? a : b;
                        });
                        var dyBox = (mainCanvas.parentElement && mainCanvas.parentElement.parentElement)
                            ? mainCanvas.parentElement.parentElement
                            : mainCanvas.parentElement;

                        if (dyBox) {
                            // Ставим ширину 100%, чтобы график дошёл до самого правого края как при первом открытии
                            dyBox.style.width = '100%';
                            if (window._uklonPortraitH > 100) {
                                dyBox.style.height = window._uklonPortraitH + 'px';
                            }
                        }
                    }
                    window.scrollTo(0, 0);
                })();
            """.trimIndent()
            webView.postDelayed({ webView.evaluateJavascript(exitLandscapeJs, null) }, 100)

            // 2. Перезапускаем обзорный режим WebView
            webView.postDelayed({
                if (isFinishing || isDestroyed) return@postDelayed
                webView.settings.useWideViewPort = false
                webView.settings.loadWithOverviewMode = false
                webView.post {
                    webView.settings.useWideViewPort = true
                    webView.settings.loadWithOverviewMode = true
                    webView.scrollTo(0, 0)
                }
            }, 220)

            // 3. После того как WebView вписал страницу, перерисовываем Dygraph под реальную 100%-ю ширину колонки
            val finalResizeJs = """
                (function() {
                    if (window._uklonIsLandscape) return;
                    var canvases = Array.from(document.querySelectorAll('canvas'));
                    if (canvases.length === 0) return;
                    var mainCanvas = canvases.reduce(function(a, b) {
                        return (a.width * a.height > b.width * b.height) ? a : b;
                    });
                    var dyBox = (mainCanvas.parentElement && mainCanvas.parentElement.parentElement)
                        ? mainCanvas.parentElement.parentElement
                        : mainCanvas.parentElement;
                    if (!dyBox) return;

                                        var realW = dyBox.clientWidth || dyBox.offsetWidth;
                    var realH = window._uklonPortraitH || dyBox.offsetHeight;
                    if (realW > 100 && realH > 100) {
                        dyBox.style.setProperty('height', realH + 'px', 'important');
                        for (var k in window) {
                            try {
                                if (window[k] && typeof window[k].resize === 'function' && typeof window[k].numRows === 'function') {
                                    window[k].resize(realW, realH);
                                }
                            } catch (e) {}
                        }
                    }

                    window.scrollTo(0, 0);
                })();
            """.trimIndent()
            webView.postDelayed({ webView.evaluateJavascript(finalResizeJs, null) }, 420)
            webView.postDelayed({ webView.evaluateJavascript("if (typeof fixUklonTable === 'function') fixUklonTable();", null) }, 300)

        }
    }



    private fun loadDevicesList() {
        devices.clear()
        customNamesMap.clear()
        val prefs = getSharedPreferences("uklon_prefs", Context.MODE_PRIVATE)

        val customJson = prefs.getString("custom_names", null)
        if (customJson != null) {
            try {
                val obj = JSONObject(customJson)
                obj.keys().forEach { ip ->
                    customNamesMap[ip] = obj.getString(ip)
                }
            } catch (_: Exception) {}
        }

        val savedJson = prefs.getString("devices_list", null)
        if (savedJson != null) {
            val array = JSONArray(savedJson)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val ip = obj.getString("ip")
                val name = customNamesMap[ip] ?: obj.getString("name")
                devices.add(name to ip)
            }
        }

        if (devices.isEmpty()) {
            devices.add("UklonNANO (Точка доступа)" to "192.168.4.1")
            devices.add("Резервный IP (Роутер)" to "192.168.0.50")
            saveDevicesList()
        }
    }

    private fun saveDevicesList() {
        val array = JSONArray()
        for ((name, ip) in devices) {
            val obj = JSONObject()
            obj.put("name", name)
            obj.put("ip", ip)
            array.put(obj)
        }
        val customObj = JSONObject()
        for ((ip, customName) in customNamesMap) {
            customObj.put(ip, customName)
        }
        getSharedPreferences("uklon_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("devices_list", array.toString())
            .putString("custom_names", customObj.toString())
            .apply()
    }


    private fun setupSpinner() {
        val prefs = getSharedPreferences("uklon_prefs", Context.MODE_PRIVATE)
        val savedIndex = prefs.getInt("selected_index", 0)
        refreshSpinner(savedIndex)

        spinnerDevices.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                prefs.edit().putInt("selected_index", position).apply()
                loadCurrentDevice()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }


    private fun refreshSpinner(selectIndex: Int = spinnerDevices.selectedItemPosition.coerceAtLeast(0)) {
        val adapter = object : android.widget.ArrayAdapter<String>(
            this,
            android.R.layout.simple_spinner_item,
            devices.map { "${it.first} (${it.second})" }
        ) {
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val view = super.getView(position, convertView, parent) as android.widget.TextView
                applyStatusStyle(view, position, isDropdown = false)
                return view
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val view = super.getDropDownView(position, convertView, parent) as android.widget.TextView
                applyStatusStyle(view, position, isDropdown = true)

                fun dismissSpinnerPopup() {
                    try {
                        var cls: Class<*>? = spinnerDevices.javaClass
                        while (cls != null) {
                            try {
                                val popupField = cls.getDeclaredField("mPopup")
                                popupField.isAccessible = true
                                val popup = popupField.get(spinnerDevices)
                                if (popup != null) {
                                    popup.javaClass.getMethod("dismiss").invoke(popup)
                                    return
                                }
                            } catch (_: NoSuchFieldException) {}
                            cls = cls.superclass
                        }
                    } catch (_: Exception) {}
                }


                // Короткий клик — выбираем устройство и закрываем список
                view.setOnClickListener {
                    dismissSpinnerPopup()
                    if (spinnerDevices.selectedItemPosition != position) {
                        spinnerDevices.setSelection(position)
                    } else {
                        loadCurrentDevice()
                    }
                }

                // Долгое нажатие — открываем окно переименования
                view.setOnLongClickListener {
                    dismissSpinnerPopup()
                    showRenameDeviceDialog(position)
                    true
                }
                return view
            }


            private fun applyStatusStyle(tv: android.widget.TextView, position: Int, isDropdown: Boolean) {
                val item = devices.getOrNull(position) ?: return
                val name = item.first
                val ip = item.second
                val isOnline = deviceStatusMap[ip]

                if (isDropdown) {
                    tv.setBackgroundColor(android.graphics.Color.parseColor("#1E1E1E"))
                    tv.setPadding(32, 28, 32, 28)
                }

                val isNeutralProfile = name.contains("(Точка доступа)", ignoreCase = true) ||
                        name.contains("(Роутер)", ignoreCase = true)

                if (isNeutralProfile) {
                    tv.text = "⚪ $name ($ip)"
                    tv.setTextColor(android.graphics.Color.parseColor("#90A4AE"))
                    return
                }

                when (isOnline) {
                    false -> {
                        tv.text = "🔴 $name ($ip)"
                        tv.setTextColor(android.graphics.Color.parseColor("#FF6E6E"))
                    }
                    true -> {
                        tv.text = "🟢 $name ($ip)"
                        tv.setTextColor(android.graphics.Color.parseColor("#E0E0E0"))
                    }
                    null -> {
                        tv.text = "$name ($ip)"
                        tv.setTextColor(android.graphics.Color.parseColor("#E0E0E0"))
                    }
                }
            }
        }
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerDevices.adapter = adapter
        if (devices.isNotEmpty()) {
            spinnerDevices.setSelection(selectIndex.coerceIn(0, devices.lastIndex))
        }
    }

    private fun showRenameDeviceDialog(position: Int) {
        val item = devices.getOrNull(position) ?: return
        val currentName = item.first
        val ip = item.second

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val inputName = EditText(this).apply {
            setText(currentName)
            setSelection(currentName.length)
            hint = "Введите новое название устройства"
        }
        layout.addView(inputName)

        AlertDialog.Builder(this)
            .setTitle("Переименовать ($ip)")
            .setView(layout)
            .setPositiveButton("Сохранить") { _, _ ->
                val newName = inputName.text.toString().trim()
                if (newName.isNotEmpty()) {
                    customNamesMap[ip] = newName
                    devices[position] = newName to ip
                    saveDevicesList()
                    refreshSpinner(spinnerDevices.selectedItemPosition)
                    Toast.makeText(this, "Сохранено: $newName", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton("Сбросить") { _, _ ->
                customNamesMap.remove(ip)
                saveDevicesList()
                Toast.makeText(this, "Ручное имя сброшено (обновится при подключении)", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }



    private fun getCurrentIp(): String {
        val idx = spinnerDevices.selectedItemPosition
        return if (idx in devices.indices) devices[idx].second else "192.168.4.1"
    }

    private fun loadCurrentDevice() {
        val ip = getCurrentIp()
        webView.loadUrl("http://$ip")
    }
    private fun switchToLoggerByIp(loggerIp: String) {
        // Сначала проверяем, есть ли уже сохранённый логгер в списке устройств (не роутер .1)
        val existingLoggerIdx = devices.indexOfFirst {
            it.first.contains("Loger", ignoreCase = true) && !it.second.endsWith(".1")
        }
        if (existingLoggerIdx != -1) {
            if (spinnerDevices.selectedItemPosition != existingLoggerIdx) {
                spinnerDevices.setSelection(existingLoggerIdx)
            }
            webView.loadUrl("http://${devices[existingLoggerIdx].second}")
            return
        }

        val cleanIp = loggerIp.trim().removePrefix("http://").removeSuffix("/")
        if (cleanIp.isEmpty() || cleanIp.endsWith(".1")) return

        var idx = devices.indexOfFirst { it.second == cleanIp }
        if (idx == -1) {
            devices.add("Loger (${cleanIp.substringAfterLast('.')})" to cleanIp)
            saveDevicesList()
            idx = devices.lastIndex
            refreshSpinner(idx)
        } else if (spinnerDevices.selectedItemPosition != idx) {
            spinnerDevices.setSelection(idx)
        }
        webView.loadUrl("http://$cleanIp")
    }
    private fun checkDevicesAvailability() {
        val snapshot = devices.toList()
        if (snapshot.isEmpty()) return

        Thread {
            val pool = java.util.concurrent.Executors.newFixedThreadPool(snapshot.size.coerceAtMost(8))
            for ((_, ip) in snapshot) {
                pool.submit {
                    val online = try {
                        val conn = java.net.URL("http://$ip").openConnection() as java.net.HttpURLConnection
                        conn.connectTimeout = 500
                        conn.readTimeout = 500
                        conn.requestMethod = "HEAD"
                        val code = conn.responseCode
                        conn.disconnect()
                        code in 200..499
                    } catch (_: Exception) {
                        false
                    }
                    deviceStatusMap[ip] = online
                }
            }
            pool.shutdown()
            try {
                pool.awaitTermination(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {}

            runOnUiThread {
                (spinnerDevices.adapter as? android.widget.BaseAdapter)?.notifyDataSetChanged()
            }
        }.start()
    }



    private fun resetPageZoom() {
        webView.setInitialScale(100)
        while (webView.zoomOut()) {
        }
        webView.scrollTo(0, webView.scrollY)
        webView.evaluateJavascript(
            "if (window._lastDygraph) { window._lastDygraph.resetZoom(); }",
            null
        )
        Toast.makeText(this, "Масштаб 100%", Toast.LENGTH_SHORT).show()
    }

    private fun showManageDialog() {
        val options = arrayOf(
            "🔍 Найти UklonNano в сети Wi-Fi",
            "➕ Добавить новое ЗУ вручную",
            "🗑️ Удалить текущее ЗУ из списка"
        )
        AlertDialog.Builder(this)
            .setTitle("Управление списком ЗУ")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> scanNetworkForDevices()
                    1 -> showAddDeviceDialog()
                    2 -> deleteCurrentDevice()
                }
            }
            .show()
    }

    private fun getLocalSubnetPrefix(): String? {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return null
        val linkProps: LinkProperties = cm.getLinkProperties(network) ?: return null
        for (linkAddress in linkProps.linkAddresses) {
            val address = linkAddress.address
            if (address is Inet4Address && !address.isLoopbackAddress) {
                val ip = address.hostAddress ?: continue
                val parts = ip.split(".")
                if (parts.size == 4) {
                    return "${parts[0]}.${parts[1]}.${parts[2]}."
                }
            }
        }
        return null
    }

    private fun extractNameFromWifiSettings(jsonText: String): String? {
        return try {
            val obj = JSONObject(jsonText)
            val p = obj.optString("P", "")
            val firstParam = p.substringBefore("|").trim()
            if (firstParam.isNotEmpty() && firstParam.length <= 32) firstParam else null
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchUrlText(urlStr: String): String? {
        return try {
            val conn = URL(urlStr).openConnection() as HttpURLConnection
            conn.connectTimeout = 450
            conn.readTimeout = 450
            conn.requestMethod = "GET"
            if (conn.responseCode == 200) {
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                text
            } else {
                conn.disconnect()
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun scanNetworkForDevices() {
        val prefix = getLocalSubnetPrefix()
        if (prefix == null) {
            Toast.makeText(this, "Подключитесь к Wi-Fi сети", Toast.LENGTH_LONG).show()
            return
        }

        val scanDialog = AlertDialog.Builder(this)
            .setTitle("Поиск устройств...")
            .setMessage("Сканирование подсети ${prefix}1 — ${prefix}254...\nЭто займёт 2–3 секунды.")
            .setCancelable(false)
            .create()
        scanDialog.show()

        Thread {
            val foundDevices = ConcurrentLinkedQueue<Triple<String, String, String?>>()
            val executor = Executors.newFixedThreadPool(40)

            for (i in 1..254) {
                val targetIp = "$prefix$i"
                executor.execute {
                    val info = detectDeviceInfo(targetIp)
                    if (info != null) {
                        foundDevices.add(Triple(targetIp, info.first, info.second))
                    }
                }
            }
            executor.shutdown()
            executor.awaitTermination(5, TimeUnit.SECONDS)
            val results = foundDevices.toList().sortedBy { it.first }
            runOnUiThread {
                scanDialog.dismiss()
                handleScanResults(results)
            }
        }.start()
    }
    private fun detectDeviceInfo(ip: String): Pair<String, String?>? {
        val body = fetchUrlText("http://$ip/") ?: return null
        val type = when {
            body.contains("Loger", ignoreCase = true) ||
                    body.contains("Unloger", ignoreCase = true) -> "Loger"
            body.contains("Uklon", ignoreCase = true) ||
                    body.contains("Ubat", ignoreCase = true) -> "UklonNano"
            else -> null
        } ?: return null
        val wifiJson = fetchUrlText("http://$ip/settings?GetSettings=WiFi")
        val mdns = if (wifiJson != null) extractNameFromWifiSettings(wifiJson) else null
        return type to mdns
    }
    private fun handleScanResults(foundList: List<Triple<String, String, String?>>) {
        if (foundList.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Ничего не найдено")
                .setMessage("Устройства UklonNano и Loger в текущей Wi-Fi сети не обнаружены.\n\nУбедитесь, что приборы включены и подключены к этому же роутеру.")
                .setPositiveButton("ОК", null)
                .show()
            return
        }
        val displayItems = Array(foundList.size) { i ->
            val (ip, typeName, mdnsName) = foundList[i]
            val titlePart = if (!mdnsName.isNullOrBlank()) "$typeName • $mdnsName" else typeName
            val alreadySaved = devices.any { it.second == ip }
            if (alreadySaved) "$titlePart ($ip) — в списке" else "$titlePart ($ip)"
        }
        val checkedItems = BooleanArray(foundList.size) { i ->
            devices.none { it.second == foundList[i].first }
        }
        AlertDialog.Builder(this)
            .setTitle("Найдено устройств: ${foundList.size}")
            .setMultiChoiceItems(displayItems, checkedItems) { _, which, isChecked ->
                checkedItems[which] = isChecked
            }
            .setPositiveButton("Добавить выбранные") { _, _ ->
                val selected = foundList.filterIndexed { index, _ -> checkedItems[index] }
                addDevicesToList(selected)
            }
            .setNeutralButton("Добавить все") { _, _ ->
                addDevicesToList(foundList)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
    private fun addDevicesToList(itemsToAdd: List<Triple<String, String, String?>>) {
        if (itemsToAdd.isEmpty()) {
            Toast.makeText(this, "Не выбрано ни одного устройства", Toast.LENGTH_SHORT).show()
            return
        }
        var addedCount = 0
        var targetIndex = -1
        for ((ip, typeName, mdnsName) in itemsToAdd) {
            val label = customNamesMap[ip] ?: if (!mdnsName.isNullOrBlank()) "$typeName • $mdnsName" else "$typeName (${ip.substringAfterLast('.')})"

            val existingIdx = devices.indexOfFirst { it.second == ip }
            if (existingIdx == -1) {
                devices.add(label to ip)
                addedCount++
                if (targetIndex == -1) targetIndex = devices.lastIndex
            } else {
                if (!mdnsName.isNullOrBlank() && devices[existingIdx].first != label) {
                    devices[existingIdx] = label to ip
                    saveDevicesList()
                }
                if (targetIndex == -1) targetIndex = existingIdx
            }
        }
        if (addedCount > 0) {
            saveDevicesList()
            Toast.makeText(this, "Добавлено новых устройств: $addedCount", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Список устройств обновлён", Toast.LENGTH_SHORT).show()
        }
        if (targetIndex != -1) {
            refreshSpinner(targetIndex)
            loadCurrentDevice()
        }
    }
    private fun showAddDeviceDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val inputName = EditText(this).apply {
            hint = "Название (например: ЗУ №2 или Гараж)"
        }
        val inputIp = EditText(this).apply {
            hint = "IP-адрес (например: 192.168.1.102)"
        }
        layout.addView(inputName)
        layout.addView(inputIp)
        AlertDialog.Builder(this)
            .setTitle("Добавить зарядное устройство")
            .setView(layout)
            .setPositiveButton("Сохранить") { _, _ ->
                val ip = inputIp.text.toString().trim()
                val name = inputName.text.toString().trim().ifEmpty { "ЗУ #${devices.size + 1}" }
                if (ip.isNotEmpty()) {
                    devices.add(name to ip)
                    saveDevicesList()
                    refreshSpinner(devices.lastIndex)
                    loadCurrentDevice()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
    private fun deleteCurrentDevice() {
        if (devices.size <= 1) {
            Toast.makeText(this, "Нельзя удалить последний адрес", Toast.LENGTH_SHORT).show()
            return
        }
        val idx = spinnerDevices.selectedItemPosition
        if (idx in devices.indices) {
            val removedName = devices[idx].first
            devices.removeAt(idx)
            saveDevicesList()
            val nextIndex = if (idx > 0) idx - 1 else 0
            getSharedPreferences("uklon_prefs", Context.MODE_PRIVATE)
                .edit()
                .putInt("selected_index", nextIndex)
                .apply()
            refreshSpinner(nextIndex)
            webView.stopLoading()
            webView.loadUrl("about:blank")
            loadCurrentDevice()
            Toast.makeText(this, "Удалено: $removedName. Переход к ${devices[nextIndex].first}", Toast.LENGTH_SHORT).show()
        }
    }
    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.setLayerType(View.LAYER_TYPE_NONE, null)
        webView.settings.apply {
            javaScriptEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = true
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            userAgentString = userAgentString.replace("; wv", "")
        }
        webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun saveBase64File(base64Data: String, fileName: String) {
                try {
                    val pureBase64 = base64Data.substringAfter(",")
                    val bytes = android.util.Base64.decode(pureBase64, android.util.Base64.DEFAULT)
                    val downloadsDir = android.os.Environment.getExternalStoragePublicDirectory(
                        android.os.Environment.DIRECTORY_DOWNLOADS
                    )
                    if (!downloadsDir.exists()) downloadsDir.mkdirs()
                    val file = java.io.File(downloadsDir, fileName)
                    file.writeBytes(bytes)
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "Настройки сохранены в Загрузки: $fileName", Toast.LENGTH_LONG).show()
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "Ошибка записи файла: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }, "AndroidDownloader")
        webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun openLogger(ip: String) {
                runOnUiThread {
                    switchToLoggerByIp(ip)
                }
            }

            @JavascriptInterface
            fun scanWifi() {
                runOnUiThread {
                    scanNetworkForDevices()
                }
            }
        }, "AndroidLoggerBridge")


        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            val guessedName = URLUtil.guessFileName(url, contentDisposition, mimeType)
                .ifBlank { "UklonNano_settings.ini" }
            if (url.startsWith("blob:") || url.startsWith("data:")) {
                val js = """
(function() {
var xhr = new XMLHttpRequest();
xhr.open('GET', '$url', true);
xhr.responseType = 'blob';
xhr.onload = function() {
if (this.status === 200) {
var reader = new FileReader();
reader.readAsDataURL(this.response);
reader.onloadend = function() {
AndroidDownloader.saveBase64File(reader.result, '$guessedName');
};
}
};
xhr.send();
})();
""".trimIndent()
                webView.evaluateJavascript(js, null)
            } else {
                try {
                    val request = android.app.DownloadManager.Request(Uri.parse(url)).apply {
                        setMimeType(mimeType)
                        addRequestHeader("User-Agent", userAgent)
                        setTitle(guessedName)
                        setDescription("Резервная копия настроек UklonNano")
                        setNotificationVisibility(
                            android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                        )
                        setDestinationInExternalPublicDir(
                            android.os.Environment.DIRECTORY_DOWNLOADS,
                            guessedName
                        )
                    }
                    val dm = getSystemService(Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
                    dm.enqueue(request)
                    Toast.makeText(this@MainActivity, "Сохранение $guessedName в Загрузки...", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "Ошибка скачивания: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            @SuppressLint("SetJavaScriptEnabled")
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?
            ): Boolean {
                val popupWebView = WebView(this@MainActivity).apply {
                    setLayerType(View.LAYER_TYPE_HARDWARE, null)
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        databaseEnabled = true
                        allowFileAccess = true
                        allowContentAccess = true
                        @Suppress("DEPRECATION")
                        allowFileAccessFromFileURLs = true
                        @Suppress("DEPRECATION")
                        allowUniversalAccessFromFileURLs = true
                        mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        builtInZoomControls = true
                        displayZoomControls = false
                        cacheMode = WebSettings.LOAD_NO_CACHE
                        userAgentString = userAgentString.replace("; wv", "")
                    }
                }
                val dialog = AlertDialog.Builder(
                    this@MainActivity,
                    android.R.style.Theme_Black_NoTitleBar_Fullscreen
                )
                    .setView(popupWebView)
                    .setNegativeButton("Закрыть график") { d, _ ->
                        popupWebView.destroy()
                        d.dismiss()
                    }
                    .create()
                popupWebView.webChromeClient = object : WebChromeClient() {
                    override fun onCloseWindow(window: WebView?) {
                        dialog.dismiss()
                    }
                    override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                        if (cm?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                            Toast.makeText(
                                this@MainActivity,
                                "График JS: ${cm.message()}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        return super.onConsoleMessage(cm)
                    }
                    override fun onShowFileChooser(
                        w: WebView?,
                        cb: ValueCallback<Array<Uri>>?,
                        params: FileChooserParams?
                    ): Boolean {

                        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            this@MainActivity.webView.webChromeClient?.onShowFileChooser(w, cb, params) ?: false
                        } else {
                            false
                        }
                    }
                }
                popupWebView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        var targetUrl = request?.url?.toString() ?: return false
                        if (targetUrl.startsWith("http") && !targetUrl.contains("192.168.")) {
                            val currentTitle = this@MainActivity.webView.title.orEmpty()
                            val selectedName = spinnerDevices.selectedItem?.toString().orEmpty()
                            val hostDrive = listOf("drive", "google", "com").joinToString(".")
                            val folderId = "1Pcc4DnkCCha_G1RMt9egw_aoEaVYJsFZ"

                            if (targetUrl.contains(hostDrive) &&
                                (currentTitle.contains("Loger", true) || selectedName.contains("Loger", true))
                            ) {
                                targetUrl = "https://$hostDrive/drive/folders/$folderId?usp=sharing"
                            }
                            try {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)))
                            } catch (_: Exception) {}
                            dialog.dismiss()
                            return true
                        }
                        return false
                    }
                }







                dialog.show()
                val transport = resultMsg?.obj as? WebView.WebViewTransport
                transport?.webView = popupWebView
                resultMsg?.sendToTarget()
                return true
            }
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                try {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                } catch (_: Exception) {}
                this@MainActivity.filePathCallback = filePathCallback

                // 1. Основной способ для Android 5+ (системный проводник, игнорирует проблемный accept=".bin")
                val openDocIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }


                // 2. Запасной способ (если системный DocumentsUI отключён в прошивке)
                val getContentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }


                return try {
                    fileChooserLauncher.launch(openDocIntent)
                    true
                } catch (_: Exception) {
                    try {
                        fileChooserLauncher.launch(getContentIntent)
                        true
                    } catch (_: Exception) {
                        this@MainActivity.filePathCallback = null
                        Toast.makeText(this@MainActivity, "Не найден проводник для выбора файла", Toast.LENGTH_LONG).show()
                        false
                    }
                }
            }

        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)

                val patchReaderJs = """
                    (function() {
                        if (window._fileReaderPatched) return;
                        window._fileReaderPatched = true;
                        var origReadAsText = FileReader.prototype.readAsText;
                        FileReader.prototype.readAsText = function(blob, encoding) {
                            var self = this;
                            if (blob && blob.size === 0 && window._injectedFileBase64) {
                                setTimeout(function() {
                                    var bin = atob(window._injectedFileBase64);
                                    var bytes = new Uint8Array(bin.length);
                                    for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
                                    var text = new TextDecoder(encoding || 'utf-8').decode(bytes);
                                    Object.defineProperty(self, 'result', { value: text });
                                    if (typeof self.onload === 'function') self.onload({ target: self });
                                    self.dispatchEvent(new Event('load'));
                                    if (typeof self.onloadend === 'function') self.onloadend({ target: self });
                                    self.dispatchEvent(new Event('loadend'));
                                }, 20);
                                return;
                            }
                            return origReadAsText.apply(this, arguments);
                        };
                        var origReadAsArrayBuffer = FileReader.prototype.readAsArrayBuffer;
                        FileReader.prototype.readAsArrayBuffer = function(blob) {
                            var self = this;
                            if (blob && blob.size === 0 && window._injectedFileBase64) {
                                setTimeout(function() {
                                    var bin = atob(window._injectedFileBase64);
                                    var bytes = new Uint8Array(bin.length);
                                    for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
                                    Object.defineProperty(self, 'result', { value: bytes.buffer });
                                    if (typeof self.onload === 'function') self.onload({ target: self });
                                    self.dispatchEvent(new Event('load'));
                                    if (typeof self.onloadend === 'function') self.onloadend({ target: self });
                                    self.dispatchEvent(new Event('loadend'));
                                }, 20);
                                return;
                            }
                            return origReadAsArrayBuffer.apply(this, arguments);
                        };
                    })();
                """.trimIndent()
                view?.evaluateJavascript(patchReaderJs, null)

                val fixGraphJs = """
(function() {
document.documentElement.style.overflowX = 'hidden';
document.body.style.overflowX = 'hidden';

// Работает на ВСЕХ страницах логгера (и на графике, и в редакторе файлов с Upload / MkFile / #tree)
var isAnyLogerPage = Boolean(
    document.getElementById('tree') ||
    document.getElementById('uploader') ||
    /Loger|Unloger|Автообновление графика|Стереть лог|MkFile/i.test(
        (document.title || '') + ' ' + (document.body ? document.body.innerText.slice(0, 600) : '')
    )
);

if (isAnyLogerPage && window.innerWidth <= window.innerHeight) {
    var padStyle = document.getElementById('uklon-left-pad');
    if (!padStyle) {
        padStyle = document.createElement('style');
        padStyle.id = 'uklon-left-pad';
        padStyle.textContent =
            'body { margin-left: 6px !important; }' +
            '#tree, #uploader { margin-left: 6px !important; }';
        (document.head || document.documentElement).appendChild(padStyle);
    }
}





document.body.style.overflowX = 'hidden';
window.fixUklonTable = function() {
    if (/Loger|Unloger/i.test(document.title)) return;

    var active = document.activeElement;
    if (active && (active.tagName === 'INPUT' || active.tagName === 'SELECT' || active.tagName === 'TEXTAREA')) {
        return;
    }

    var alBox = document.getElementById('Al');
    var tabel = document.getElementById('Tabel');
    if (!alBox || !tabel) return;

    // 1. Расширяем поле Дельта (dlim0, dlim1...), чтобы свободно вмещались 4 знака (например, -150)
    var dlimInputs = alBox.querySelectorAll('input[id^="dlim"]');
    dlimInputs.forEach(function(el) {
        el.style.setProperty('width', '46px', 'important');
        el.style.setProperty('padding-left', '2px', 'important');
        el.style.setProperty('padding-right', '2px', 'important');
        el.style.setProperty('box-sizing', 'border-box', 'important');
    });

    // 2. Слегка корректируем ширину поля "Триггер" (Kod0, Kod1...), чтобы компенсировать расширение Дельты
    var isLandscape = window.innerWidth > window.innerHeight;
    var kodInputs = alBox.querySelectorAll('input[id^="Kod"]');
    kodInputs.forEach(function(el) {
        if (isLandscape) {
            el.setAttribute('size', '22');
            el.style.setProperty('width', '175px', 'important');
        } else {
            el.setAttribute('size', '24');
            el.style.setProperty('width', '185px', 'important');
        }
    });

    // 3. Измеряем реальную ширину первой строки (от левого края #Al до правого края кнопки "+")
    alBox.style.zoom = '1';
    var addBtn = document.getElementById('Add0');
    var rowRealW = addBtn ? (addBtn.offsetLeft + addBtn.offsetWidth + 12) : 1380;

    // Доступная ширина внутри блока настроек
    var settingsBox = document.getElementById('SettingsView');
    var availW = settingsBox ? (settingsBox.clientWidth - 28) : (tabel.offsetWidth - 16);

    if (availW > 100 && rowRealW > 100) {
        var newZoom = Math.min(1, availW / rowRealW);
        alBox.style.zoom = newZoom.toFixed(4);
    }

    // 4. Пересчитываем координаты красных и синих заголовков (Δ сдвинется точно по центру нового широкого поля)
    if (typeof window.RedrawHead === 'function') {
        window.RedrawHead();
    }
};










fixUklonTable();
setInterval(fixUklonTable, 1000);
setTimeout(fixUklonTable, 400);
setTimeout(fixUklonTable, 1200);
setTimeout(fixUklonTable, 2500);
window.addEventListener('resize', fixUklonTable);
function fixDarkSkinLabels() {
    var rootStyle = window.getComputedStyle(document.documentElement);
    var varColor = rootStyle.getPropertyValue('--text-color').trim().toLowerCase();
    var bodyColor = window.getComputedStyle(document.body).color;

    // Если активен тёмный скин (текст белый), задаём ярко-жёлтый цвет #FFD600
    var isDark = (varColor === '#fff' || varColor === '#ffffff' || bodyColor === 'rgb(255, 255, 255)');
    var targetColor = isDark ? '#FFD600' : (varColor || bodyColor);

    var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null, false);
    var nodes = [];
    var n;
    while (n = walker.nextNode()) {
        if (n.nodeValue && (n.nodeValue.indexOf('Доступ к настройкам') !== -1 || n.nodeValue.indexOf('Показать движки') !== -1)) {
            nodes.push(n);
        }
    }
    nodes.forEach(function(textNode) {
        var parent = textNode.parentElement;
        if (!parent) return;
        if (!parent.classList.contains('uklon-label-fixed')) {
            var span = document.createElement('span');
            span.className = 'uklon-label-fixed';
            parent.insertBefore(span, textNode);
            span.appendChild(textNode);
            parent = span;
        }
        if (targetColor) {
            parent.style.setProperty('color', targetColor, 'important');
        }
    });
}

fixDarkSkinLabels();
function fixFirmwareLink() {
    var pageContent = (document.title || '') + ' ' + (document.body ? document.body.innerText : '');
    if (!/Loger|Unloger|SD карты логера/i.test(pageContent)) return;

    var host = ['drive', 'google', 'com'].join('.');
    var path = ['drive', 'folders', '1Pcc4DnkCCha_G1RMt9egw_aoEaVYJsFZ'].join('/');

    var NEW_FIRMWARE_URL = 'https://' + host + '/' + path;

    document.querySelectorAll('a').forEach(function(a) {
        var text = (a.textContent || '').trim();
        var href = a.getAttribute('href') || '';
        if (/Скачать файлы прошивки/i.test(text) || href.indexOf('google') !== -1) {
            a.setAttribute('href', NEW_FIRMWARE_URL);
            a.setAttribute('target', '_blank');
        }
    });
}


fixFirmwareLink();
function bindHeaderLoggerLink() {
    if (/Loger|Unloger/i.test(document.title)) return;

    // 1. Заранее вытягиваем прописанный IP логгера из настроек Wi-Fi зарядного устройства
    if (!window._savedLoggerIp) {
        fetch('/settings?GetSettings=WiFi')
            .then(function(r) { return r.ok ? r.json() : null; })
            .then(function(data) {
                if (!data) return;
                // Ищем IP-адрес логгера в полях JSON-ответа настроек Wi-Fi
                var raw = JSON.stringify(data);
                var matches = raw.match(/\b\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}\b/g) || [];
                var curHost = location.hostname;
                var subnetPrefix = curHost.split('.').slice(0, 3).join('.') + '.';
                for (var i = matches.length - 1; i >= 0; i--) {
                    var ip = matches[i];
                    if (ip !== curHost &&
                        ip.indexOf(subnetPrefix) === 0 &&
                        !/\.1$|\.255$|\.0$/.test(ip)
                    ) {
                        window._savedLoggerIp = ip;
                        break;
                    }
                }

            })
            .catch(function() {});
    }

    // 2. Перехватываем нажатие на ссылку «Логер» в шапке
    document.querySelectorAll('a').forEach(function(a) {
        if (a.dataset.loggerHooked) return;
        var text = (a.textContent || '').trim();
        var href = a.getAttribute('href') || '';
        if (/Логер/i.test(text) || /loger/i.test(href)) {
            a.dataset.loggerHooked = '1';
            a.removeAttribute('target');
            a.addEventListener('click', function(e) {
                var targetIp = window._savedLoggerIp;
                if (!targetIp && /^http:\/\/(\d+\.\d+\.\d+\.\d+)/.test(a.href)) {
                    targetIp = RegExp.$1;
                }
                if (targetIp && window.AndroidLoggerBridge) {
                    e.preventDefault();
                    e.stopPropagation();
                    window.AndroidLoggerBridge.openLogger(targetIp);
                }
            }, true);
        }
    });
}
bindHeaderLoggerLink();
setTimeout(bindHeaderLoggerLink, 1000);

setTimeout(fixFirmwareLink, 800);
document.addEventListener('click', function() { setTimeout(fixFirmwareLink, 200); });


setTimeout(fixDarkSkinLabels, 600);
document.addEventListener('click', function() { setTimeout(fixDarkSkinLabels, 150); });
document.addEventListener('change', function() { setTimeout(fixDarkSkinLabels, 150); });

if (window._dygraphHooked) return;
window._dygraphHooked = true;
function forceRepaint(el) {
if (!el) return;
el.style.transform = 'translateZ(0)';
el.style.opacity = '0.999';
setTimeout(function() {
el.style.opacity = '1';
}, 50);
}
                        var checkTimer = setInterval(function() {
                            if (typeof window.Dygraph !== 'undefined' && !window.Dygraph._patched) {
                                // Проверяем, не Loger ли это (на Loger штатный Dygraph работает сам, вмешательство ломает парсинг CSV)
                                var isLoger = /Loger|Unloger/i.test(document.title + ' ' + (document.body ? document.body.innerText.slice(0, 300) : ''));
                                
									                                if (isLoger) {
                                    window.Dygraph._patched = true;
                                    clearInterval(checkTimer);

                                    // Задаём желаемую высоту графика при первом открытии в вертикальном режиме
                                    var PORTRAIT_RATIO = 1.93; // <-- Ваш коэффициент высоты (можно менять, например 1.50 или 1.93)
                                    var initTries = 0;
                                    var initSizeTimer = setInterval(function() {
                                        initTries++;
                                        if (initTries > 25) { clearInterval(initSizeTimer); return; }
                                        if (window.innerWidth > window.innerHeight) return; // Только для вертикального экрана

                                        var canvases = Array.from(document.querySelectorAll('canvas'));
                                        if (canvases.length === 0) return;

                                        var mainCanvas = canvases.reduce(function(a, b) {
                                            return (a.width * a.height > b.width * b.height) ? a : b;
                                        });
                                        var dyBox = (mainCanvas.parentElement && mainCanvas.parentElement.parentElement)
                                            ? mainCanvas.parentElement.parentElement
                                            : mainCanvas.parentElement;
                                        if (!dyBox) return;

                                        var pw = dyBox.clientWidth || dyBox.offsetWidth;
                                        if (pw > 100) {
                                            var ph = Math.round(pw * PORTRAIT_RATIO);
                                            window._uklonPortraitW = pw;
                                            window._uklonPortraitH = ph;
                                            dyBox.style.setProperty('height', ph + 'px', 'important');
                                            for (var k in window) {
                                                try {
                                                    if (window[k] && typeof window[k].resize === 'function' && typeof window[k].numRows === 'function') {
                                                        window[k].resize(pw, ph);
                                                    }
                                                } catch (e) {}
                                            }
                                            clearInterval(initSizeTimer);
                                        }
                                    }, 300);

                                

                                    return;
                                }

                                var OrigDygraph = window.Dygraph;
                                window.Dygraph = function(div, data, opts) {
                                    opts = opts || {};
                                    if (!opts.width) opts.width = Math.max(div.clientWidth || 0, 680);
                                    if (!opts.height) opts.height = Math.max(div.clientHeight || 0, 380);
                                    var instance = new OrigDygraph(div, data, opts);
                                    window._lastDygraph = instance;

                                    forceRepaint(div);
                                    setTimeout(function() {
                                        try {
                                            if (instance && typeof instance.numRows === 'function' && instance.numRows() > 0) {
                                                instance.resize(680, 380);
                                                forceRepaint(div);
                                            }
                                        } catch (e) {}
                                    }, 400);
                                    return instance;
                                };
                                window.Dygraph.prototype = OrigDygraph.prototype;
                                window.Dygraph._patched = true;
                                clearInterval(checkTimer);
                            }
                        }, 200);

})();
""".trimIndent()
                view?.evaluateJavascript(fixGraphJs, null)
                val extractMdnsJs = """
(function() {
fetch('/settings?GetSettings=WiFi')
.then(function(r) { return r.ok ? r.json() : null; })
.then(function(data) {
if (data && data.P) {
var name = String(data.P).split('|')[0].trim();
if (name) window._uklonDetectedName = name;
}
})
.catch(function() {});
})();
""".trimIndent()
                view?.evaluateJavascript(extractMdnsJs, null)
                view?.postDelayed({

                    view.evaluateJavascript("(window._uklonDetectedName || '')") { rawName ->
                        val detectedName = rawName?.trim('"')?.trim().orEmpty()
                        if (detectedName.isNotEmpty() && detectedName != "null") {
                            val currentIdx = spinnerDevices.selectedItemPosition
                            if (currentIdx in devices.indices) {
                                val (oldName, ip) = devices[currentIdx]
                                if (!customNamesMap.containsKey(ip)) {
                                    val baseName = oldName.substringBefore(" •").trim()
                                    val newLabel = "$baseName • $detectedName"
                                    if (oldName != newLabel) {
                                        devices[currentIdx] = newLabel to ip
                                        saveDevicesList()
                                        refreshSpinner()
                                    }
                                }
                            }
                        }
                    }
                }, 800)

            }
            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    val ip = getCurrentIp()
                    val deviceName = devices.getOrNull(spinnerDevices.selectedItemPosition)?.first ?: "Устройство"
                    val errorHtml = """
<!DOCTYPE html>
<html lang="ru">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<style>
  * { box-sizing: border-box; margin: 0; padding: 0; }
  body {
    background-color: #121212;
    color: #E0E0E0;
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
    min-height: 100vh;
    display: flex;
    align-items: center;
    justify-content: center;
    padding: 20px;
  }
  .card {
    background: #1E1E1E;
    border: 1px solid #2E2E2E;
    border-radius: 16px;
    padding: 24px 20px;
    max-width: 360px;
    width: 100%;
    text-align: center;
    box-shadow: 0 8px 24px rgba(0, 0, 0, 0.45);
  }
  .icon {
    width: 56px;
    height: 56px;
    margin: 0 auto 14px;
    border-radius: 50%;
    background: rgba(255, 82, 82, 0.12);
    border: 1px solid rgba(255, 82, 82, 0.35);
    display: flex;
    align-items: center;
    justify-content: center;
    font-size: 26px;
  }
  h2 {
    font-size: 19px;
    font-weight: 600;
    color: #FFFFFF;
    margin-bottom: 6px;
  }
  .ip-badge {
    display: inline-block;
    background: #262626;
    color: #00E5FF;
    border: 1px solid #333333;
    border-radius: 8px;
    padding: 4px 12px;
    font-family: monospace;
    font-size: 14px;
    margin: 8px 0 16px;
  }
  table.info {
    width: 100%;
    border-collapse: collapse;
    margin-bottom: 18px;
    font-size: 13px;
    text-align: left;
    background: #171717;
    border-radius: 10px;
    overflow: hidden;
  }
  table.info td {
    padding: 9px 12px;
    border-bottom: 1px solid #262626;
  }
  table.info tr:last-child td {
    border-bottom: none;
  }
  td.label {
    color: #9E9E9E;
    width: 38%;
  }
  td.val {
    color: #ECECEC;
    font-weight: 500;
    text-align: right;
  }
  .hint {
    font-size: 13px;
    line-height: 1.45;
    color: #B0B0B0;
    margin-bottom: 20px;
  }
  .btn-group {
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
  button {
    width: 100%;
    padding: 12px;
    border-radius: 10px;
    border: none;
    font-size: 14px;
    font-weight: 600;
    cursor: pointer;
  }
  .btn-primary {
    background: #00E5FF;
    color: #0B1416;
  }
  .btn-secondary {
    background: #2A2A2A;
    color: #FFFFFF;
    border: 1px solid #3A3A3A;
  }
</style>
</head>
<body>
  <div class="card">
    <div class="icon">📡</div>
    <h2>Нет связи с устройством</h2>
    <div class="ip-badge">http://$ip</div>

    <table class="info">
      <tr>
        <td class="label">Устройство</td>
        <td class="val">$deviceName</td>
      </tr>
      <tr>
        <td class="label">Статус</td>
        <td class="val" style="color:#FF6E6E;">Не отвечает</td>
      </tr>
      <tr>
        <td class="label">Совет</td>
        <td class="val">Проверьте Wi-Fi и питание</td>
      </tr>
    </table>

    <p class="hint">
      Убедитесь, что прибор включён и подключён к той же сети Wi-Fi, или запустите автопоиск устройств.
    </p>

    <div class="btn-group">
      <button class="btn-primary" onclick="location.href='http://$ip'">↻ Повторить подключение</button>
      <button class="btn-secondary" onclick="if(window.AndroidLoggerBridge) AndroidLoggerBridge.scanWifi();">🔍 Найти в сети Wi-Fi</button>
    </div>
  </div>
</body>
</html>
                    """.trimIndent()
                    webView.loadDataWithBaseURL(null, errorHtml, "text/html", "UTF-8", null)
                }
            }
        }
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent?): Boolean {
        val handled = super.dispatchTouchEvent(ev)
        if (ev?.action == android.view.MotionEvent.ACTION_UP) {
            val delays = longArrayOf(1500L, 4000L)
            for (delay in delays) {
                webView.postDelayed({
                    if (isFinishing || isDestroyed) return@postDelayed
                    // Не трогаем высоту WebView, если открыта экранная клавиатура
                    val insets = androidx.core.view.ViewCompat.getRootWindowInsets(window.decorView)
                    val isKeyboardVisible = insets?.isVisible(WindowInsetsCompat.Type.ime()) == true
                    if (isKeyboardVisible) return@postDelayed

                    val params = webView.layoutParams
                    val origHeight = webView.height
                    if (origHeight > 10) {
                        params.height = origHeight - 1
                        webView.layoutParams = params
                        webView.post {
                            params.height = LinearLayout.LayoutParams.MATCH_PARENT
                            webView.layoutParams = params
                            webView.invalidate()
                        }
                    }
                }, delay)
            }
        }
        return handled
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        })
    }
}
