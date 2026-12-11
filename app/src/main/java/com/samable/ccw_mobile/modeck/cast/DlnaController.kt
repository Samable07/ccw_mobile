package com.samable.ccw_mobile.modeck.cast

import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** AVTransport SOAP 控制：SetAVTransportURI / Play / Stop */
object DlnaController {
    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .build()

    /** 推流地址下发给电视并开始播放 */
    fun castTo(controlUrl: String, streamUrl: String, title: String): Boolean {
        val metadata = didl(title)
        val set = soap(
            controlUrl, "SetAVTransportURI",
            "<InstanceID>0</InstanceID>" +
                "<CurrentURI>$streamUrl</CurrentURI>" +
                "<CurrentURIMetaData>${escape(metadata)}</CurrentURIMetaData>"
        )
        if (!set) { return false }
        return soap(controlUrl, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")
    }

    fun stop(controlUrl: String): Boolean =
        soap(controlUrl, "Stop", "<InstanceID>0</InstanceID>")

    private fun didl(title: String): String =
        "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
            "<item id=\"modeck\" parentID=\"0\" restricted=\"1\">" +
            "<dc:title>${escape(title)}</dc:title>" +
            "<upnp:class>object.item.videoItem</upnp:class>" +
            "</item></DIDL-Lite>"

    private fun soap(controlUrl: String, action: String, args: String): Boolean {
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body><u:$action xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">$args</u:$action></s:Body>" +
            "</s:Envelope>"
        return try {
            client.newCall(
                Request.Builder()
                    .url(controlUrl)
                    .header("SOAPACTION", "\"urn:schemas-upnp-org:service:AVTransport:1#$action\"")
                    .post(body.toRequestBody("text/xml; charset=\"utf-8\"".toMediaType()))
                    .build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) { false } else {
                    !(resp.body?.string()?.contains("UPnPError") ?: true)
                }
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun escape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
}
