package com.example.openwrtmanager

import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private val client = OpenWrtRpcClient()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }
        scroll.addView(root)

        val prefs = getSharedPreferences("openwrt_prefs", MODE_PRIVATE)

        val ipInput = EditText(this).apply {
            hint = "IP адрес (например, 192.168.1.1)"
            setText(prefs.getString("ip", "192.168.1.1"))
        }
        val userInput = EditText(this).apply {
            hint = "Логин (root)"
            setText(prefs.getString("user", "root"))
        }
        val passInput = EditText(this).apply {
            hint = "Пароль"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("pass", ""))
        }

        val connectBtn = Button(this).apply { text = "Подключиться" }
        val statusText = TextView(this).apply {
            text = "Ожидание подключения..."
            textSize = 15f
            setPadding(0, 24, 0, 24)
        }

        val controlPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        val refreshBtn = Button(this).apply { text = "🔄 Обновить все данные" }
        val wifiBtn = Button(this).apply { text = "📶 Перезапустить Wi-Fi" }
        val rebootBtn = Button(this).apply { text = "⚠️ Перезагрузить роутер" }

        val ifaceHeader = TextView(this).apply {
            text = "\nСетевые интерфейсы и VPN:"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
        }
        val ifaceContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val clientsHeader = TextView(this).apply {
            text = "\nПодключённые устройства (нажмите для Wake-on-LAN):"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
        }
        val clientsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        controlPanel.addView(refreshBtn)
        controlPanel.addView(wifiBtn)
        controlPanel.addView(rebootBtn)
        controlPanel.addView(ifaceHeader)
        controlPanel.addView(ifaceContainer)
        controlPanel.addView(clientsHeader)
        controlPanel.addView(clientsContainer)

        root.addView(ipInput)
        root.addView(userInput)
        root.addView(passInput)
        root.addView(connectBtn)
        root.addView(statusText)
        root.addView(controlPanel)

        setContentView(scroll)

        fun refreshAll() {
            lifecycleScope.launch {
                statusText.text = "Обновление данных..."
                client.getSystemStatus().onSuccess { statusText.text = it }

                client.getInterfaces().onSuccess { list ->
                    ifaceContainer.removeAllViews()
                    list.forEach { iface ->
                        val stateStr = if (iface.isUp) "ВКЛ 🟢" else "ВЫКЛ 🔴"
                        val btn = Button(this@MainActivity).apply {
                            text = "${iface.name} (${iface.proto}) — $stateStr"
                            setOnClickListener {
                                lifecycleScope.launch {
                                    client.toggleInterface(iface.name, !iface.isUp)
                                    Toast.makeText(this@MainActivity, "Переключение ${iface.name}...", Toast.LENGTH_SHORT).show()
                                    refreshAll()
                                }
                            }
                        }
                        ifaceContainer.addView(btn)
                    }
                }

                client.getConnectedClients().onSuccess { clients ->
                    clientsContainer.removeAllViews()
                    if (clients.isEmpty()) {
                        clientsContainer.addView(TextView(this@MainActivity).apply { text = "Нет активных DHCP-клиентов" })
                    }
                    clients.forEach { dev ->
                        val itemView = Button(this@MainActivity).apply {
                            text = "${dev.hostname}\nIP: ${dev.ip} | MAC: ${dev.mac}"
                            isAllCaps = false
                            setOnClickListener {
                                val broadcast = ipInput.text.toString().substringBeforeLast(".") + ".255"
                                lifecycleScope.launch {
                                    client.sendWakeOnLan(dev.mac, broadcast).onSuccess {
                                        Toast.makeText(this@MainActivity, "WoL-пакет отправлен на ${dev.hostname}", Toast.LENGTH_SHORT).show()
                                    }.onFailure {
                                        Toast.makeText(this@MainActivity, "Ошибка WoL: ${it.message}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                        clientsContainer.addView(itemView)
                    }
                }
            }
        }

        connectBtn.setOnClickListener {
            val ip = ipInput.text.toString().trim()
            val user = userInput.text.toString().trim()
            val pass = passInput.text.toString()

            prefs.edit().putString("ip", ip).putString("user", user).putString("pass", pass).apply()

            lifecycleScope.launch {
                statusText.text = "Подключение..."
                client.login(ip, user, pass).onSuccess {
                    controlPanel.visibility = View.VISIBLE
                    refreshAll()
                }.onFailure { err ->
                    controlPanel.visibility = View.GONE
                    statusText.text = "Ошибка входа: ${err.message}"
                }
            }
        }

        refreshBtn.setOnClickListener { refreshAll() }

        wifiBtn.setOnClickListener {
            lifecycleScope.launch {
                client.restartWifi().onSuccess {
                    Toast.makeText(this@MainActivity, "Wi-Fi перезапускается", Toast.LENGTH_SHORT).show()
                }
            }
        }

        rebootBtn.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Перезагрузка")
                .setMessage("Перезагрузить роутер сейчас?")
                .setPositiveButton("Да") { _, _ ->
                    lifecycleScope.launch {
                        client.reboot()
                        statusText.text = "Роутер перезагружается..."
                        controlPanel.visibility = View.GONE
                    }
                }
                .setNegativeButton("Отмена", null)
                .show()
        }
    }
}
