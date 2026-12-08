package com.example.openwrtmanager

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

data class NetworkInterface(val name: String, val isUp: Boolean, val proto: String)
data class ClientDevice(val hostname: String, val ip: String, val mac: String)

class OpenWrtRpcClient {
    private var baseUrl: String = ""
    private var sessionId: String = "00000000000000000000000000000000"

    suspend fun login(host: String, user: String, pass: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val cleanHost = if (host.startsWith("http")) host.trimEnd('/') else "http://${host.trimEnd('/')}"
            baseUrl = "$cleanHost/ubus"
            sessionId = "00000000000000000000000000000000"

            val params = JSONObject().apply {
                put("username", user)
                put("password", pass)
            }
            val response = callRpc("session", "login", params)
            val resultArr = response.getJSONArray("result")
            if (resultArr.getInt(0) == 0) {
                sessionId = resultArr.getJSONObject(1).getString("ubus_rpc_session")
                Result.success(sessionId)
            } else {
                Result.failure(Exception("Неверный логин или пароль"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getSystemStatus(): Result<String> = withContext(Dispatchers.IO) {
        try {
            val boardRes = callRpc("system", "board", JSONObject()).getJSONArray("result").getJSONObject(1)
            val infoRes = callRpc("system", "info", JSONObject()).getJSONArray("result").getJSONObject(1)

            val model = boardRes.optString("model", "Неизвестно")
            val release = boardRes.optJSONObject("release")?.optString("description", "") ?: ""
            val uptimeSec = infoRes.optLong("uptime", 0)
            val hours = uptimeSec / 3600
            val mins = (uptimeSec % 3600) / 60

            val mem = infoRes.optJSONObject("memory")
            val totalMem = (mem?.optLong("total", 1) ?: 1) / 1024 / 1024
            val freeMem = (mem?.optLong("free", 0) ?: 0) / 1024 / 1024
            val usedMem = totalMem - freeMem

            Result.success(
                """
                Модель: $model
                Прошивка: $release
                Аптайм: ${hours}ч ${mins}м
                ОЗУ: $usedMem МБ / $totalMem МБ
                """.trimIndent()
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getConnectedClients(): Result<List<ClientDevice>> = withContext(Dispatchers.IO) {
        try {
            val res = callRpc("luci-rpc", "getDHCPLeases", JSONObject())
            val leases = res.getJSONArray("result").getJSONObject(1).optJSONArray("dhcp_leases") ?: JSONArray()
            val list = mutableListOf<ClientDevice>()
            for (i in 0 until leases.length()) {
                val item = leases.getJSONObject(i)
                val name = item.optString("hostname").ifEmpty { "Без имени" }
                val ip = item.optString("ipaddr", "—")
                val mac = item.optString("macaddr", "—").uppercase()
                list.add(ClientDevice(name, ip, mac))
            }
            Result.success(list)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getInterfaces(): Result<List<NetworkInterface>> = withContext(Dispatchers.IO) {
        try {
            val res = callRpc("network.interface", "dump", JSONObject())
            val ifaces = res.getJSONArray("result").getJSONObject(1).optJSONArray("interface") ?: JSONArray()
            val list = mutableListOf<NetworkInterface>()
            for (i in 0 until ifaces.length()) {
                val item = ifaces.getJSONObject(i)
                val name = item.optString("interface")
                if (name != "loopback") {
                    list.add(
                        NetworkInterface(
                            name = name,
                            isUp = item.optBoolean("up", false),
                            proto = item.optString("proto", "")
                        )
                    )
                }
            }
            Result.success(list)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun toggleInterface(name: String, turnUp: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val action = if (turnUp) "up" else "down"
            callRpc("network.interface.$name", action, JSONObject())
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun sendWakeOnLan(macAddress: String, broadcastIp: String = "192.168.1.255"): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val cleanMac = macAddress.replace(":", "").replace("-", "")
            require(cleanMac.length == 12) { "Неверный формат MAC-адреса" }

            val macBytes = ByteArray(6) { i ->
                cleanMac.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            val packetBytes = ByteArray(6 + 16 * macBytes.size)
            for (i in 0 until 6) packetBytes[i] = 0xFF.toByte()
            for (i in 6 until packetBytes.size step macBytes.size) {
                System.arraycopy(macBytes, 0, packetBytes, i, macBytes.size)
            }

            val address = InetAddress.getByName(broadcastIp)
            val packet = DatagramPacket(packetBytes, packetBytes.size, address, 9)
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.send(packet)
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun reboot(): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            callRpc("system", "reboot", JSONObject())
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun restartWifi(): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            callRpc("network.wireless", "up", JSONObject())
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun callRpc(namespace: String, method: String, params: JSONObject): JSONObject {
        val url = URL(baseUrl)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json")
            connectTimeout = 5000
            readTimeout = 5000
            doOutput = true
        }

        val rpcParams = JSONArray().apply {
            put(sessionId)
            put(namespace)
            put(method)
            put(params)
        }

        val payload = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", "call")
            put("params", rpcParams)
        }

        conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
        val responseText = conn.inputStream.bufferedReader().use { it.readText() }
        return JSONObject(responseText)
    }
}
