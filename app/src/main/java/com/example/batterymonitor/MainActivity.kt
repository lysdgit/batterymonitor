package com.example.batterymonitor

import android.content.Context
import android.os.*
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.method.PasswordTransformationMethod
import android.util.Log
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.ui.semantics.text
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : AppCompatActivity() {

    private lateinit var textBattery: TextView
    private lateinit var editDeviceName: EditText
    private lateinit var editFrequency: EditText
    private lateinit var editServerHost: EditText
    private lateinit var btnUpload: Button
    private lateinit var textStatus: TextView
    private lateinit var toggleShowName: ToggleButton

    private var uploadJob: Job? = null
    private var frequencySeconds = 600 // 默认600秒（可调整）
    private var deviceName = ""
    private var serverHost = "192.168.2.201" // 默认服务器主机
    private val prefs by lazy { getSharedPreferences("battery_prefs", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.d("MainActivity", "onCreate started")
        setContentView(R.layout.activity_main)

        val rootLayout = findViewById<LinearLayout>(R.id.rootLayout)

        textBattery = findViewById(R.id.textBattery)
        editDeviceName = findViewById(R.id.editDeviceName)
        editFrequency = findViewById(R.id.editFrequency)
        btnUpload = findViewById(R.id.btnUpload)

        // 创建 textStatus
        textStatus = TextView(this)

        // 创建 toggleShowName
        toggleShowName = ToggleButton(this)
        toggleShowName.text = "显示敏感信息"
        toggleShowName.textOn = "隐藏敏感信息"
        toggleShowName.textOff = "显示敏感信息"
        toggleShowName.isChecked = true
        toggleShowName.setOnCheckedChangeListener { _, isChecked ->
            val inputType = if (isChecked) {
                InputType.TYPE_CLASS_TEXT
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            editDeviceName.inputType = inputType
            editServerHost.inputType = inputType
            Log.d("MainActivity", "Sensitive info visibility toggled: $isChecked")
        }

        // 新增：服务器主机输入
        editServerHost = EditText(this)
        editServerHost.hint = "服务器主机 (IP 或域名 需写上端口号)"
        serverHost = prefs.getString("server_host", "192.168.2.201:5000") ?: "192.168.2.201:5000"
        editServerHost.setText(serverHost)

        // 为 editServerHost 添加实时监听器：修改立即保存
        editServerHost.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val newHost = s.toString().trim()
                if (newHost.isNotEmpty()) {
                    serverHost = newHost
                    prefs.edit().putString("server_host", serverHost).apply()
                    Log.d("MainActivity", "Server host updated: $serverHost")
                }
            }
        })

        // 添加视图到布局，按指定顺序
        val btnIndex = rootLayout.indexOfChild(btnUpload)
        rootLayout.addView(editServerHost, btnIndex) // 在 btnUpload 前添加服务器地址
        rootLayout.addView(toggleShowName, btnIndex + 1) // 在 btnUpload 后添加切换按钮
        rootLayout.addView(textStatus) // 最后添加状态文本

        // 读取保存的设备名称
        deviceName = prefs.getString("device_name", "") ?: ""
        editDeviceName.setText(deviceName)
        Log.d("MainActivity", "Loaded device name: $deviceName")

        // 设置默认频率输入为600秒
        editFrequency.setText("600")
        frequencySeconds = 600
        Log.d("MainActivity", "Default frequency set to: $frequencySeconds seconds")

        // 为 editFrequency 添加实时监听器：修改立即生效于自动上传
        editFrequency.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val newFreq = s.toString().toIntOrNull() ?: 30
                if (newFreq < 30) frequencySeconds = 30
                else if (newFreq > 24*60*60) frequencySeconds = 24*60*60
                else frequencySeconds = newFreq
                Log.d("MainActivity", "Frequency changed via editFrequency: $frequencySeconds seconds")

                // 立即重启自动上传循环，让新延时生效
                restartAutoUploadWithNewFrequency()
            }
        })

        // 更新当前电量显示
        updateBatteryLevel()

        // 上传按钮点击事件（手动上传，仍使用当前 frequencySeconds）
        btnUpload.setOnClickListener {
            Log.d("MainActivity", "Manual upload button clicked")
            saveDeviceName()
            // 检查 deviceName 是否有效（saveDeviceName 已设置或保持原值）
            if (!deviceName.matches(Regex("(?=.*[a-zA-Z])(?=.*\\d)[a-zA-Z\\d]{8}"))) {
                Log.w("MainActivity", "Invalid device name for manual upload: $deviceName")
                Toast.makeText(this, "请设置有效的设备名称：8位，包含字母和数字", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startUploadProcess()
        }

        // 启动自动上传
        startAutoUpload()
        Log.d("MainActivity", "onCreate completed")
    }

    private fun saveDeviceName() {
        Log.d("MainActivity", "saveDeviceName started")
        val name = editDeviceName.text.toString()
        Log.d("MainActivity", "Attempting to save device name: $name")
        if (name.isEmpty() || !name.matches(Regex("(?=.*[a-zA-Z])(?=.*\\d)[a-zA-Z\\d]{8}"))) {
            Log.w("MainActivity", "Invalid device name format: $name")
            Toast.makeText(this, "设备名称必须8位，包含字母和数字", Toast.LENGTH_SHORT).show()
            return
        }
        deviceName = name
        prefs.edit().putString("device_name", deviceName).apply()
        Log.d("MainActivity", "Device name saved successfully: $deviceName")
    }

    private fun getMaskedDeviceName(): String {
        return if (toggleShowName.isChecked) deviceName else "********"
    }

    private fun getMaskedServerHost(): String {
        return if (toggleShowName.isChecked) serverHost else "********"
    }

    private fun updateBatteryLevel(): Int {
        Log.d("MainActivity", "updateBatteryLevel started")
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        textBattery.text = "当前电量: $level%"
        Log.d("MainActivity", "Battery level updated: $level%")
        return level
    }

    private fun startUploadProcess() {
        Log.d("MainActivity", "startUploadProcess started (Manual)")
        // frequencySeconds 已由 TextWatcher 或默认值实时更新，这里无需再解析 editFrequency
        Log.d("MainActivity", "Manual upload frequency: $frequencySeconds seconds")
        uploadBattery(isAuto = false)
    }

    // 新增：仅读取电量，不更新UI（用于后台线程）
    private fun readBatteryLevel(): Int {
        Log.d("MainActivity", "readBatteryLevel started (background)")
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        Log.d("MainActivity", "Battery level read (background): $level%")
        return level
    }

    // 新增：仅更新UI（用于主线程）
    private fun updateBatteryUI(level: Int) {
        Log.d("MainActivity", "updateBatteryUI started (main thread)")
        textBattery.text = "当前电量: $level%"
        Log.d("MainActivity", "Battery UI updated: $level%")
    }

    private fun uploadBattery(isAuto: Boolean = true) {
        val uploadType = if (isAuto) "Auto" else "Manual"
        Log.d("MainActivity", "$uploadType uploadBattery started for device: $deviceName to host: $serverHost")

        // 在后台线程读取电量（安全）
        val level = readBatteryLevel()

        // 切换到主线程更新UI
        CoroutineScope(Dispatchers.Main).launch {
            updateBatteryUI(level)
        }

        val timestamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val url = URL("http://$serverHost/upload")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true

                val json = JSONObject()
                json.put("battery", level)
                json.put("table", deviceName)

                conn.outputStream.use { it.write(json.toString().toByteArray()) }

                val responseCode = conn.responseCode
                val responseMsg = try {
                    conn.inputStream.bufferedReader().readText()
                } catch (e: IOException) {
                    conn.errorStream?.bufferedReader()?.readText() ?: e.message ?: "Unknown error"
                }

                // 使用 try-catch 块来安全地解析 JSON
                val statusMessage = try {
                    // 1. 将 responseMsg 解析成一个 JSONObject
                    val jsonResponse = JSONObject(responseMsg)
                    // 2. 从 JSONObject 中获取 "status" 字段的值
                    jsonResponse.getString("status")
                } catch (e: Exception) {
                    // 如果解析失败或 responseMsg 不是一个有效的 JSON，则使用原始的 responseMsg
                    responseMsg
                }
                Log.d("MainActivity", "Parsed status message: $statusMessage") // 添加日志，方便调试
                Log.d("MainActivity", "[$timestamp] $uploadType upload response for $deviceName (battery: $level%) to $serverHost: $responseCode - $responseMsg")

                withContext(Dispatchers.Main) {
                    val maskedName = getMaskedDeviceName()
//                    textStatus.text = "[$timestamp] $maskedName: 电量 $level% 上传($uploadType): $responseCode - $responseMsg"
                    textStatus.text = "[$timestamp] $maskedName: $level% $uploadType - $statusMessage"
                }
                conn.disconnect()
            } catch (e: Exception) {
                Log.e("MainActivity", "[$timestamp] $uploadType upload failed for $deviceName to $serverHost: ${e.message}")
                withContext(Dispatchers.Main) {
                    val maskedName = getMaskedDeviceName()
                    val maskedHost = getMaskedServerHost()
                    val errorMsg = if (e.message?.contains(serverHost) == true) {
                        e.message?.replace(serverHost, maskedHost) ?: "Unknown error"
                    } else {
                        e.message ?: "Unknown error"
                    }
                    textStatus.text = "[$timestamp] $maskedName: 上传失败 - $errorMsg"
                }
                e.printStackTrace()
            }
        }
    }

    private fun startAutoUpload() {
        Log.d("MainActivity", "startAutoUpload started")
        uploadJob?.cancel()
        uploadJob = CoroutineScope(Dispatchers.IO).launch {
            Log.d("MainActivity", "Auto upload loop started with frequency: $frequencySeconds seconds")
            while (true) {
                val name = prefs.getString("device_name", "") ?: ""
                Log.d("MainActivity", "Auto upload checking device name: $name")
                if (name.isEmpty() || !name.matches(Regex("(?=.*[a-zA-Z])(?=.*\\d)[a-zA-Z\\d]{8}"))) {
                    Log.w("MainActivity", "Invalid device name for auto upload: $name, skipping")
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, "请设置有效的设备名称：8位，包含字母和数字", Toast.LENGTH_SHORT).show()
                        textStatus.text = "设备名称无效，跳过上传"
                    }
                } else {
                    deviceName = name
                    Log.d("MainActivity", "Valid device name for auto upload: $deviceName")
                    uploadBattery(isAuto = true)
                }
                delay(frequencySeconds * 1000L)
            }
        }
        Log.d("MainActivity", "startAutoUpload completed")
    }

    // 新增：重启自动上传循环（用于频率变化时）
    private fun restartAutoUploadWithNewFrequency() {
        Log.d("MainActivity", "restartAutoUploadWithNewFrequency called with new frequency: $frequencySeconds seconds")
        uploadJob?.cancel()
        startAutoUpload()  // 重启循环，使用新的 frequencySeconds
    }

    override fun onDestroy() {
        Log.d("MainActivity", "onDestroy started")
        super.onDestroy()
        uploadJob?.cancel()
        Log.d("MainActivity", "uploadJob cancelled in onDestroy")
    }
}