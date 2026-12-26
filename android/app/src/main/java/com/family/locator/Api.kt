package com.family.locator

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Talks to the same Supabase backend as the web app. */
object Api {
    private const val URL_BASE = "https://llhscpontjqwwcokahjz.supabase.co/rest/v1/rpc/"
    private const val KEY = "sb_publishable_Isjl2ZHFKD5zAUdWKopqbw_FpEzgkHc"

    class ApiError(msg: String) : Exception(msg)

    fun call(fn: String, args: JSONObject): String {
        val c = URL(URL_BASE + fn).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 15000; c.readTimeout = 15000
        c.setRequestProperty("apikey", KEY)
        c.setRequestProperty("Authorization", "Bearer $KEY")
        c.setRequestProperty("Content-Type", "application/json")
        c.doOutput = true
        c.outputStream.use { it.write(args.toString().toByteArray()) }
        val code = c.responseCode
        val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
        c.disconnect()
        if (code !in 200..299) {
            val msg = try { JSONObject(body).optString("message", "Error $code") } catch (e: Exception) { "Error $code" }
            throw ApiError(msg)
        }
        return body
    }

    fun join(code: String, name: String): Pair<String, String> {
        val arr = JSONArray(call("family_join", JSONObject().put("p_code", code).put("p_name", name)))
        val o = arr.getJSONObject(0)
        return o.getString("device_id") to o.getString("device_token")
    }

    fun report(id: String, token: String, lat: Double, lng: Double, acc: Float, battery: Int?) {
        call("family_report", JSONObject().put("p_device", id).put("p_token", token)
            .put("p_lat", lat).put("p_lng", lng).put("p_accuracy", acc.toDouble())
            .put("p_battery", battery ?: JSONObject.NULL))
    }

    fun check(id: String, token: String): Boolean =
        call("family_check", JSONObject().put("p_device", id).put("p_token", token).put("p_sharing", true)).trim() == "true"

    fun leave(id: String, token: String) {
        call("family_leave", JSONObject().put("p_device", id).put("p_token", token))
    }
}

object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("family", Context.MODE_PRIVATE)
    fun deviceId(c: Context) = p(c).getString("id", null)
    fun token(c: Context) = p(c).getString("token", null)
    fun name(c: Context) = p(c).getString("name", null)
    fun save(c: Context, id: String, token: String, name: String) =
        p(c).edit().putString("id", id).putString("token", token).putString("name", name).apply()
    fun lastSent(c: Context) = p(c).getLong("last_sent", 0L)
    fun setLastSent(c: Context, t: Long) = p(c).edit().putLong("last_sent", t).apply()
    fun clear(c: Context) = p(c).edit().clear().apply()
}
