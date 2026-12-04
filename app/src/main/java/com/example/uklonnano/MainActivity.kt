package com.example.uklonnano

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Uri
import android.os.Bundle
import android.view.View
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

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var spinnerDevices: Spinner

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private val devices = mutableListOf<Pair<String, String>>()
    private lateinit var spinnerAdapter: ArrayAdapter<String>

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        val results: Array<Uri>? = if (result.resultCode == RESULT_OK && data != null) {
            when {
                data.clipData != null -> {
                    Array(data.clipData!!.itemCount) { i -> data.clipData!!.getItemAt(i).uri }
                }
                data.data != null -> arrayOf(data.data!!)
                else -> null
            }
        } else {
            null
        }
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

        findViewById<Button>(R.id.btnManageIp).setOnClickListener { showManageDialog() }
        findViewById<Button>(R.id.btnReload).setOnClickListener { loadCurrentDevice() }
		findViewById<Button>(R.id.btnResetZoom).setOnClickListener { resetPageZoom() }


        setupWebView()
        setupBackNavigation()
        loadCurrentDevice()
    }

    private fun loadDevicesList() {
        devices.clear()
        val prefs = getSharedPreferences("uklon_prefs", Context.MODE_PRIVATE)
        val savedJson = prefs.getString("devices_list", null)

        if (savedJson != null) {
            val array = JSONArray(savedJson)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                devices.add(obj.getString("name") to obj.getString("ip"))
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
        getSharedPreferences("uklon_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("devices_list", array.toString())
            .apply()
    }

    private fun setupSpinner() {
        val labels = devices.map { "${it.first} (${it.second})" }.toMutableList()
        spinnerAdapter = object : ArrayAdapter<String>(
            this,
            android.R.layout.simple_spinner_item,
            labels
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent) as TextView
                view.setTextColor(Color.parseColor("#00E5FF"))
                view.textSize = 14f
                return view
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getDropDownView(position, convertView, parent) as TextView
                view.setBackgroundColor(Color.parseColor("#1E1E1E"))
                view.setTextColor(Color.WHITE)
                view.setPadding(24, 24, 24, 24)
                return view
            }
        }
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerDevices.adapter = spinnerAdapter

        val prefs = getSharedPreferences("uklon_prefs", Context.MODE_PRIVATE)
        val savedIndex = prefs.getInt("selected_index", 0)
        if (savedIndex in devices.indices) {
            spinnerDevices.setSelection(savedIndex)
        }

        spinnerDevices.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                prefs.edit().putInt("selected_index", position).apply()
                loadCurrentDevice()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun refreshSpinner(selectIndex: Int) {
        spinnerAdapter.clear()
        spinnerAdapter.addAll(devices.map { "${it.first} (${it.second})" })
        spinnerAdapter.notifyDataSetChanged()
        if (selectIndex in devices.indices) {
            spinnerDevices.setSelection(selectIndex)
        }
    }

    private fun getCurrentIp(): String {
        val idx = spinnerDevices.selectedItemPosition
        return if (idx in devices.indices) devices[idx].second else "192.168.4.1"
    }

    private fun loadCurrentDevice() {
        val ip = getCurrentIp()
        webView.loadUrl("http://$ip")
    }
	    private fun resetPageZoom() {
        // Возвращаем масштаб страницы WebView к исходному (100%) и прокручиваем в левый край
        webView.setInitialScale(100)
        while (webView.zoomOut()) {
            // Плавно сбрасываем приближение до минимального (100%)
        }
        webView.scrollTo(0, webView.scrollY)
        // Если на странице открыт график Dygraphs, также сбрасываем его внутренний зум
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
            // Храним пару: IP -> Название ("Loger" или "UklonNano")
            val foundDevices = ConcurrentLinkedQueue<Pair<String, String>>()
            val executor = Executors.newFixedThreadPool(40)

            for (i in 1..254) {
                val targetIp = "$prefix$i"
                executor.execute {
                    val deviceType = detectDeviceType(targetIp)
                    if (deviceType != null) {
                        foundDevices.add(targetIp to deviceType)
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

    // Возвращает "Loger", "UklonNano" или null, если это другое устройство
    private fun detectDeviceType(ip: String): String? {
        return try {
            val url = URL("http://$ip/")
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 450
            conn.readTimeout = 450
            conn.requestMethod = "GET"
            val code = conn.responseCode
            if (code == 200) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                when {
                    body.contains("Loger", ignoreCase = true) ||
                    body.contains("Unloger", ignoreCase = true) -> "Loger"
                    body.contains("Uklon", ignoreCase = true) ||
                    body.contains("Ubat", ignoreCase = true) -> "UklonNano"
                    else -> null
                }
            } else {
                conn.disconnect()
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun handleScanResults(foundList: List<Pair<String, String>>) {
        if (foundList.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Ничего не найдено")
                .setMessage("Устройства UklonNano и Loger в текущей Wi-Fi сети не обнаружены.\n\nУбедитесь, что приборы включены и подключены к этому же роутеру.")
                .setPositiveButton("ОК", null)
                .show()
            return
        }

        val displayItems = Array(foundList.size) { i ->
            val (ip, typeName) = foundList[i]
            val alreadySaved = devices.any { it.second == ip }
            if (alreadySaved) "$typeName ($ip) — уже в списке" else "$typeName ($ip)"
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

    private fun addDevicesToList(itemsToAdd: List<Pair<String, String>>) {
        if (itemsToAdd.isEmpty()) {
            Toast.makeText(this, "Не выбрано ни одного устройства", Toast.LENGTH_SHORT).show()
            return
        }

        var addedCount = 0
        var targetIndex = -1

        for ((ip, typeName) in itemsToAdd) {
            val existingIdx = devices.indexOfFirst { it.second == ip }
            if (existingIdx == -1) {
                devices.add("$typeName (${ip.substringAfterLast('.')})" to ip)
                addedCount++
                if (targetIndex == -1) targetIndex = devices.lastIndex
            } else if (targetIndex == -1) {
                targetIndex = existingIdx
            }
        }

        if (addedCount > 0) {
            saveDevicesList()
            Toast.makeText(this, "Добавлено новых устройств: $addedCount", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Выбранные устройства уже были в списке", Toast.LENGTH_SHORT).show()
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
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                progressBar.progress = newProgress
            }

            // Выводим ошибки JS на экран, чтобы сразу видеть, если скрипт графика ругается
            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                if (consoleMessage?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    Toast.makeText(
                        this@MainActivity,
                        "JS Error: ${consoleMessage.message()} (строка ${consoleMessage.lineNumber()})",
                        Toast.LENGTH_LONG
                    ).show()
                }
                return super.onConsoleMessage(consoleMessage)
            }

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
                        return this@MainActivity.webView.webChromeClient?.onShowFileChooser(w, cb, params) ?: false
                    }
                }

                popupWebView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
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

                val getContentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }

                return try {
                    fileChooserLauncher.launch(Intent.createChooser(getContentIntent, "Выберите файл"))
                    true
                } catch (e: Exception) {
                    try {
                        val fallbackIntent = Intent(Intent.ACTION_PICK)
                        fileChooserLauncher.launch(fallbackIntent)
                        true
                    } catch (e2: Exception) {
                        this@MainActivity.filePathCallback = null
                        Toast.makeText(this@MainActivity, "Установите любой файловый менеджер", Toast.LENGTH_LONG).show()
                        false
                    }
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
override fun onPageFinished(view: WebView?, url: String?) {
    super.onPageFinished(view, url)
    val fixGraphJs = """
        (function() {
            // === НАЧАЛО ВСТАВКИ: запрет горизонтального скролла на уровне страницы ===
            document.documentElement.style.overflowX = 'hidden';
            document.body.style.overflowX = 'hidden';
            // === КОНЕЦ ВСТАВКИ ===

function fitWideTables() {
    var screenW = document.documentElement.clientWidth || window.innerWidth;
    if (!screenW || screenW < 200) return;

    document.querySelectorAll('table').forEach(function(tbl) {
        if (tbl.id === 'Tabel' || (tbl.rows.length > 0 && tbl.rows[0].cells.length <= 3)) return;
        // Пропускаем скрытые таблицы
        if (tbl.offsetParent === null) return;

        // Находим голубой блок настроек (#SettingsView или ближайший контейнер с фоном/рамкой)
        var box = tbl.closest('#SettingsView');
        if (!box) {
            box = tbl.parentElement;
            while (box && box !== document.body) {
                var csBox = window.getComputedStyle(box);
                if (csBox.borderStyle !== 'none' || csBox.backgroundImage !== 'none' ||
                    (csBox.backgroundColor && csBox.backgroundColor !== 'rgba(0, 0, 0, 0)' && csBox.backgroundColor !== 'transparent')) {
                    break;
                }
                box = box.parentElement;
            }
        }
        if (!box || box === document.body) box = tbl.parentElement;

        // Сбрасываем трансформацию, чтобы узнать натуральную ширину таблицы
        var prevTransform = tbl.style.transform;
        tbl.style.transform = 'none';
        tbl.style.zoom = '';
        tbl.style.width = 'auto';

        var naturalW = tbl.scrollWidth || tbl.getBoundingClientRect().width;
        var naturalH = tbl.scrollHeight || tbl.offsetHeight;

        var boxRect = box.getBoundingClientRect();
        var cs = window.getComputedStyle(box);
        var padL = parseFloat(cs.paddingLeft) || 0;
        var padR = parseFloat(cs.paddingRight) || 0;

        // Реальная внутренняя ширина голубого поля минус желаемые отступы (по 12px с каждой стороны)
        var sideGap = 12;
        var innerBoxW = (boxRect.width > 50 ? boxRect.width : screenW - 20) - padL - padR;
        var targetW = innerBoxW - (sideGap * 2);

        if (naturalW > targetW && targetW > 100) {
            var ratio = targetW / naturalW;

            var wrapper = tbl.parentElement;
            if (!wrapper || !wrapper.classList.contains('uklon-table-fit-wrap')) {
                wrapper = document.createElement('div');
                wrapper.className = 'uklon-table-fit-wrap';
                tbl.parentNode.insertBefore(wrapper, tbl);
                wrapper.appendChild(tbl);
            }

            var finalW = Math.floor(naturalW * ratio);
            var finalH = Math.ceil(naturalH * ratio);

            // Жёстко ограничиваем обёртку и центрируем её внутри голубого блока
            wrapper.style.cssText =
                'display: block !important;' +
                'width: ' + finalW + 'px !important;' +
                'max-width: ' + finalW + 'px !important;' +
                'height: ' + finalH + 'px !important;' +
                'margin: 6px auto !important;' +
                'padding: 0 !important;' +
                'overflow: hidden !important;' +
                'border: none !important;' +
                'background: transparent !important;' +
                'position: relative !important;';

            tbl.style.cssText +=
                ';transform-origin: top left !important;' +
                'transform: scale(' + ratio + ') !important;' +
                'position: absolute !important;' +
                'left: 0px !important;' +
                'top: 0px !important;' +
                'margin: 0 !important;';
        } else {
            tbl.style.transform = prevTransform;
        }
    });
}

fitWideTables();
setTimeout(fitWideTables, 300);
setTimeout(fitWideTables, 1000);
setTimeout(fitWideTables, 2500);
window.addEventListener('resize', fitWideTables);

// Автоматический пересчёт при любом изменении DOM (открытие настроек, смена скина, обновление данных)
if (!window._uklonTableObserver) {
    window._uklonTableObserver = new MutationObserver(function() {
        clearTimeout(window._uklonFitTimer);
        window._uklonFitTimer = setTimeout(fitWideTables, 150);
    });
    window._uklonTableObserver.observe(document.body, { childList: true, subtree: true, attributes: true, attributeFilter: ['style', 'class'] });
}


            if (window._dygraphHooked) return;
            window._dygraphHooked = true;

            // ... дальше идёт ваш код с forceRepaint, Dygraph patch и т.д. без изменений ...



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
                                var OrigDygraph = window.Dygraph;
                                window.Dygraph = function(div, data, opts) {
                                    opts = opts || {};
                                    opts.width = Math.max(div.clientWidth || 0, 680);
                                    opts.height = Math.max(div.clientHeight || 0, 380);
                                    var instance = new OrigDygraph(div, data, opts);
                                    window._lastDygraph = instance;
                                    
                                    // Принудительно заставляем Android WebView отрисовать canvas на экран
                                    forceRepaint(div);
                                    setTimeout(function() {
                                        instance.resize(680, 380);
                                        forceRepaint(div);
                                    }, 250);
                                    setTimeout(function() {
                                        instance.resize(680, 380);
                                        forceRepaint(div);
                                    }, 1000);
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
            }


            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    val ip = getCurrentIp()
                    val errorHtml = """
                        <html><body style="background:#121212;color:#fff;font-family:sans-serif;text-align:center;padding-top:60px;">
                        <h2 style="color:#FF5252;">Нет связи с устройством</h2>
                        <p>Не удалось подключиться к <b>http://$ip</b></p>
                        <p style="color:#aaa;font-size:14px;">Нажмите <b>«+ / −»</b> сверху → <b>«Найти UklonNano / Loger в сети Wi-Fi»</b></p>
                        </body></html>
                    """.trimIndent()
                    webView.loadDataWithBaseURL(null, errorHtml, "text/html", "UTF-8", null)
                }
            }
        }


}
    // Принудительная перекомпоновка WebView после нажатий (заменяет блокировку/разблокировку экрана для отрисовки Dygraphs)
    override fun dispatchTouchEvent(ev: android.view.MotionEvent?): Boolean {
        val handled = super.dispatchTouchEvent(ev)
        if (ev?.action == android.view.MotionEvent.ACTION_UP) {
            // Запускаем перерисовку через 1.5 сек и 4 сек (время загрузки CSV с ESP8266)
            val delays = longArrayOf(1500L, 4000L)
            for (delay in delays) {
                webView.postDelayed({
                    if (isFinishing || isDestroyed) return@postDelayed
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

