package com.shadow.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import androidx.compose.ui.graphics.toArgb
import kotlin.math.roundToInt
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

internal const val EXTRA_LIFE_SHARE_BATCH = "com.shadow.app.extra.LIFE_SHARE_BATCH"
internal const val ACTION_COLLECT_TEXT = "com.shadow.app.action.COLLECT_TEXT"

internal fun isLifeShareLink(text: String): Boolean {
    val uri = runCatching { java.net.URI(text) }.getOrNull() ?: return false
    return uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank()
}

class ShareDestinationActivity : Activity() {
    private var dialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        applyShadowTheme()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val share = try {
            ReceivedShare.read(intent) { uri ->
                checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
                    PackageManager.PERMISSION_GRANTED
            }
        } catch (error: IllegalArgumentException) {
            showError(error.message ?: "分享内容格式有误。")
            return
        } catch (_: RuntimeException) {
            showError("无法读取这次分享，请从原应用重新分享。")
            return
        }

        val choices = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val inset = (20 * resources.displayMetrics.density).toInt()
            setPadding(inset, inset / 2, inset, 0)
        }
        val isLight = TypedValue().also { theme.resolveAttribute(android.R.attr.isLightTheme, it, true) }.data != 0
        fun option(title: String, destination: ShareTarget, unavailable: String? = null) {
            choices.addView(Button(this).apply {
                val mark = when (destination) {
                    ShareTarget.LIFE -> Mark.Life
                    ShareTarget.ASSISTANT -> Mark.Assistant
                    ShareTarget.LIBRARY -> Mark.Library
                }
                styleShareChoice(mark, dark = !isLight, enabled = unavailable == null)
                text = title
                setOnClickListener {
                    if (!isFinishing) {
                        try {
                            startActivity(share.intentFor(this@ShareDestinationActivity, destination))
                            finish()
                        } catch (_: SecurityException) {
                            showError("附件的读取权限已失效，请从原应用重新分享。")
                        } catch (_: ActivityNotFoundException) {
                            showError("无法打开所选页面。")
                        }
                    }
                }
            })
            if (unavailable != null) choices.addView(TextView(this).apply { text = unavailable })
        }
        val lifeText = share.text.orEmpty().trim()
        val lifeLimit = when {
            isLifeShareLink(lifeText) && lifeText.length > 2000 ->
                "Life 收录的链接最多可含 2000 字。"
            lifeText.length > 100_000 -> "Life 每篇文字最多可含 100000 字。"
            else -> null
        }
        option("收录到 Life", ShareTarget.LIFE, lifeLimit)
        val assistantLimit = when {
            share.uris.size > 8 -> "助手一次最多接收 8 个附件。"
            (share.text?.trim()?.length ?: 0) > 4000 -> "助手一次最多接收 4000 字。"
            else -> null
        }
        option("发给助手", ShareTarget.ASSISTANT, assistantLimit)
        if (share.uris.isEmpty()) {
            val reason = if (share.text.orEmpty().length > PersonalLibraryFile.maxBody)
                "本机资料每篇最多 ${PersonalLibraryFile.maxBody} 字。" else null
            option("存入我的资料", ShareTarget.LIBRARY, reason)
        }
        dialog = AlertDialog.Builder(this)
            .setTitle("分享到 Shadow")
            .setView(ScrollView(this).apply { addView(choices) })
            .setNegativeButton("取消") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun showError(message: String) {
        dialog?.dismiss()
        dialog = AlertDialog.Builder(this).setTitle("无法接收分享").setMessage(message)
            .setPositiveButton("关闭") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
    }

    override fun onDestroy() {
        dialog?.dismiss()
        super.onDestroy()
    }
}

private fun Button.styleShareChoice(mark: Mark, dark: Boolean, enabled: Boolean) {
    val density = resources.displayMetrics.density
    fun dp(value: Int) = (value * density).roundToInt()
    val ink = mark.inkFor(dark)
    val fill = GradientDrawable().apply {
        cornerRadius = dp(15).toFloat()
        setColor(if (enabled) mark.washFor(dark).toArgb() else Mark.Profile.washFor(dark).toArgb())
        setStroke(dp(2), ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(ink.toArgb(), android.graphics.Color.TRANSPARENT),
        ))
    }
    backgroundTintList = null
    stateListAnimator = null
    background = RippleDrawable(ColorStateList.valueOf(ink.copy(alpha = .17f).toArgb()), fill, null)
    setTextColor((if (enabled) ink else Mark.Profile.inkFor(dark).copy(alpha = .6f)).toArgb())
    isAllCaps = false
    isEnabled = enabled
    minHeight = dp(50)
    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        .apply { bottomMargin = dp(6) }
}

internal enum class ShareTarget { LIFE, ASSISTANT, LIBRARY }

internal data class ReceivedShare(val text: String?, val uris: List<Uri>, val type: String) {
    fun intentFor(activity: Activity, target: ShareTarget): Intent {
        val outgoing = when (target) {
            ShareTarget.LIFE -> Intent(activity, LifeShareActivity::class.java)
                .putExtra(EXTRA_LIFE_SHARE_BATCH, java.util.UUID.randomUUID().toString().replace("-", ""))
            else -> Intent(activity, MainActivity::class.java)
        }
        outgoing.action = when {
            target == ShareTarget.LIBRARY -> ACTION_COLLECT_TEXT
            uris.size > 1 -> Intent.ACTION_SEND_MULTIPLE
            else -> Intent.ACTION_SEND
        }
        outgoing.type = type
        text?.let { outgoing.putExtra(Intent.EXTRA_TEXT, it) }
        if (uris.isNotEmpty()) {
            if (uris.size == 1) outgoing.putExtra(Intent.EXTRA_STREAM, uris.single())
            else outgoing.putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            outgoing.clipData = ClipData("Shadow", arrayOf(type), ClipData.Item(uris.first())).apply {
                uris.drop(1).forEach { addItem(ClipData.Item(it)) }
            }
            outgoing.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return outgoing
    }

    companion object {
        @Suppress("DEPRECATION")
        fun read(intent: Intent, canRead: (Uri) -> Boolean): ReceivedShare {
            val processText = intent.action == Intent.ACTION_PROCESS_TEXT
            require(processText || intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE) {
                "请选择分享或发送选中文字。"
            }
            val clip = intent.clipData
            val items = clip?.let { data -> (0 until data.itemCount).map(data::getItemAt) }.orEmpty()
            val key = if (processText) Intent.EXTRA_PROCESS_TEXT else Intent.EXTRA_TEXT
            val text = when (val raw = intent.extras?.get(key)) {
                null -> if (processText) null else items.mapNotNull { it.text?.toString() }.joinToString("\n\n")
                is CharSequence -> raw.toString()
                is List<*> -> {
                    require(intent.action == Intent.ACTION_SEND_MULTIPLE && raw.all { it is CharSequence }) { "分享文字格式有误。" }
                    raw.joinToString("\n\n")
                }
                else -> throw IllegalArgumentException("分享文字格式有误。")
            }?.takeIf(String::isNotBlank)

            val uris = linkedSetOf<Uri>()
            if (!processText) {
                items.mapNotNullTo(uris) { it.uri }
                when (val raw = intent.extras?.get(Intent.EXTRA_STREAM)) {
                    null -> Unit
                    is Uri -> uris.add(raw)
                    is List<*> -> raw.forEach {
                        require(it is Uri) { "分享附件格式有误。" }
                        uris.add(it)
                    }
                    else -> throw IllegalArgumentException("分享附件格式有误。")
                }
            }
            require(uris.isNotEmpty() || text != null) { "没有可接收的文字或附件。" }
            val mime = intent.type ?: clip?.description?.let { if (it.mimeTypeCount > 0) it.getMimeType(0) else null }
            if (uris.isEmpty()) {
                require(mime?.startsWith("text/", ignoreCase = true) == true) { "文字分享需要文本类型。" }
                return ReceivedShare(text, emptyList(), "text/plain")
            }
            require(uris.all { it.scheme == "content" && !it.authority.isNullOrBlank() }) { "请从原应用分享可读取的文件。" }
            require(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0 && uris.all(canRead)) {
                "没有附件的临时读取权限，请从原应用重新分享。"
            }
            return ReceivedShare(text, uris.toList(), mime?.takeIf { '/' in it } ?: "application/octet-stream")
        }
    }
}
