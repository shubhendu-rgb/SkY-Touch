package com.example.util

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Tiny Google Drive v3 REST client (OkHttp, so no big Google client library is needed).
 * Everything happens in the hidden "appDataFolder" space.
 */
object DriveApi {
    private const val FILES = "https://www.googleapis.com/drive/v3/files"
    private const val UPLOAD = "https://www.googleapis.com/upload/drive/v3/files"
    private val JSON_TYPE = "application/json; charset=UTF-8".toMediaType()

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .writeTimeout(40, TimeUnit.SECONDS)
            .build()
    }

    class DriveException(val code: Int, message: String, val apiDisabled: Boolean = false) : IOException(message)

    data class RemoteFile(val id: String, val createdAt: Long, val device: String?, val appVersion: String?)

    /** Newest file with this name in the app data folder, or null when there is none. */
    fun find(token: String, name: String): RemoteFile? {
        val url = FILES.toHttpUrl().newBuilder()
            .addQueryParameter("spaces", "appDataFolder")
            .addQueryParameter("q", "name = '$name' and trashed = false")
            .addQueryParameter("orderBy", "modifiedTime desc")
            .addQueryParameter("pageSize", "5")
            .addQueryParameter("fields", "files(id,name,modifiedTime,appProperties)")
            .build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token").get().build()
        client.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw error(resp.code, body)
            val files = JSONObject(body).optJSONArray("files") ?: return null
            if (files.length() == 0) return null
            val f = files.getJSONObject(0)
            val props = f.optJSONObject("appProperties")
            return RemoteFile(
                id = f.getString("id"),
                createdAt = props?.optString("createdAt")?.toLongOrNull() ?: 0L,
                device = props?.optString("device")?.takeIf { it.isNotBlank() },
                appVersion = props?.optString("appVersion")?.takeIf { it.isNotBlank() }
            )
        }
    }

    /**
     * Creates the file, or overwrites it when [knownId] (or an existing file with the same name) is there.
     * Returns the file id.
     */
    fun upsert(token: String, name: String, content: String, props: Map<String, String>, knownId: String?): String {
        var id = knownId
        if (id != null) {
            try {
                return send(token, name, content, props, id)
            } catch (e: DriveException) {
                if (e.code != 404) throw e
                id = null // the remembered file is gone (or belongs to another account): look again
            }
        }
        id = find(token, name)?.id
        return send(token, name, content, props, id)
    }

    private fun send(token: String, name: String, content: String, props: Map<String, String>, id: String?): String {
        val meta = JSONObject().put("name", name).put("appProperties", JSONObject(props))
        if (id == null) meta.put("parents", JSONArray().put("appDataFolder"))

        val body = MultipartBody.Builder("sky_touch_backup_boundary")
            .setType("multipart/related".toMediaType())
            .addPart(meta.toString().toRequestBody(JSON_TYPE))
            .addPart(content.toRequestBody(JSON_TYPE))
            .build()

        val url = (if (id == null) UPLOAD else "$UPLOAD/$id").toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", "id")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .method(if (id == null) "POST" else "PATCH", body)
            .build()

        client.newCall(request).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw error(resp.code, text)
            return JSONObject(text).getString("id")
        }
    }

    fun download(token: String, id: String): String {
        val url = "$FILES/$id".toHttpUrl().newBuilder().addQueryParameter("alt", "media").build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token").get().build()
        client.newCall(request).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw error(resp.code, text)
            return text
        }
    }

    private fun error(code: Int, body: String): DriveException {
        var message = "Google Drive error $code"
        var disabled = false
        try {
            val err = JSONObject(body).optJSONObject("error")
            val apiMessage = err?.optString("message").orEmpty()
            val reason = err?.optJSONArray("errors")?.optJSONObject(0)?.optString("reason").orEmpty()
            disabled = reason == "accessNotConfigured" || apiMessage.contains("has not been used", true) ||
                apiMessage.contains("is disabled", true)
            if (apiMessage.isNotBlank()) message = apiMessage
        } catch (_: Exception) {
        }
        return DriveException(code, message, disabled)
    }
}
