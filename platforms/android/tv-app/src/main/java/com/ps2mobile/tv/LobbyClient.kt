package com.ps2mobile.tv

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object LobbyClient {
    private const val BASE = "https://remote-play.armsx2mail.workers.dev/v1/armsx2/lobbies"
    private val alphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

    fun normalize(text: String): String? {
        val code = text.uppercase().filterNot { it.isWhitespace() || it == '-' }
        return code.takeIf { it.length == 6 && it.all { char -> char in alphabet } }
    }

    fun offer(code: String): JSONObject? {
        val connection = URL("$BASE/$code").openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            if (connection.responseCode != 200) return null
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
            val offer = json.optString("offer")
            runCatching { JSONObject(offer) }.getOrNull()
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

    fun answer(code: String, answer: JSONObject): Boolean {
        val connection = URL("$BASE/$code/answer").openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(JSONObject().put("answer", answer.toString()).toString().toByteArray()) }
            connection.responseCode == 204
        } catch (_: Exception) {
            false
        } finally {
            connection.disconnect()
        }
    }
}
