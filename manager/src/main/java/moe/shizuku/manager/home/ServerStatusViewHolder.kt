package moe.shizuku.manager.home

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import com.google.android.material.card.MaterialCardView
import moe.shizuku.manager.R
import moe.shizuku.manager.app.ThemeHelper
import moe.shizuku.manager.databinding.HomeItemContainerBinding
import moe.shizuku.manager.databinding.HomeServerStatusBinding
import moe.shizuku.manager.model.ServiceStatus
import rikka.html.text.HtmlCompat
import rikka.html.text.toHtml
import rikka.recyclerview.BaseViewHolder
import rikka.recyclerview.BaseViewHolder.Creator
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuApiConstants

class ServerStatusViewHolder(private val binding: HomeServerStatusBinding, root: View) :
    BaseViewHolder<ServiceStatus>(root) {

    companion object {
        val CREATOR = Creator<ServiceStatus> { inflater: LayoutInflater, parent: ViewGroup? ->
            val outer = HomeItemContainerBinding.inflate(inflater, parent, false)
            val inner = HomeServerStatusBinding.inflate(inflater, outer.root, true)
            ServerStatusViewHolder(inner, outer.root)
        }
    }

    private inline val textView get() = binding.text1
    private inline val summaryView get() = binding.text2
    private inline val iconView get() = binding.icon

    override fun onBind() {
        val context = itemView.context
        val status = data
        val ok = status.isRunning
        val isRoot = status.uid == 0
        val apiVersion = status.apiVersion
        val patchVersion = status.patchVersion
        if (ok) {
            iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_server_ok_24dp))
        } else {
            iconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_server_error_24dp))
        }

        val user = if (isRoot) "root" else "adb"
        val versionStr = "${apiVersion}.${patchVersion}"
        val needsUpdate = ok && (apiVersion != Shizuku.getLatestServiceVersion() || patchVersion != ShizukuApiConstants.SERVER_PATCH_VERSION)

        when (ThemeHelper.getUiStyle()) {
            ThemeHelper.UI_STYLE_TERMINAL -> {
                bindTerminalStyle(context, ok, user, versionStr, needsUpdate)
            }
            ThemeHelper.UI_STYLE_NOTHING -> {
                bindNothingStyle(context, ok, user, versionStr, needsUpdate)
            }
            ThemeHelper.UI_STYLE_BENTO -> {
                bindDefaultText(context, ok, user, versionStr, needsUpdate)
                bindBentoHeroCard(context, ok)
            }
            ThemeHelper.UI_STYLE_GLASS -> {
                bindDefaultText(context, ok, user, versionStr, needsUpdate)
                bindGlassHeroCard(context, ok)
            }
            else -> {
                bindDefaultText(context, ok, user, versionStr, needsUpdate)
            }
        }
    }

    private fun bindDefaultText(
        context: Context,
        ok: Boolean,
        user: String,
        versionStr: String,
        needsUpdate: Boolean
    ) {
        val title = if (ok) {
            context.getString(R.string.home_status_service_is_running, context.getString(R.string.app_name))
        } else {
            context.getString(R.string.home_status_service_not_running, context.getString(R.string.app_name))
        }
        val summary = if (ok) {
            if (needsUpdate) {
                context.getString(
                    R.string.home_status_service_version_update, user,
                    versionStr,
                    "${Shizuku.getLatestServiceVersion()}.${ShizukuApiConstants.SERVER_PATCH_VERSION}"
                )
            } else {
                context.getString(R.string.home_status_service_version, user, versionStr)
            }
        } else {
            ""
        }
        textView.text = title.toHtml(HtmlCompat.FROM_HTML_OPTION_TRIM_WHITESPACE)
        summaryView.text = summary.toHtml(HtmlCompat.FROM_HTML_OPTION_TRIM_WHITESPACE)
        summaryView.visibility = if (TextUtils.isEmpty(summaryView.text)) View.GONE else View.VISIBLE
    }

    private fun bindTerminalStyle(
        context: Context,
        ok: Boolean,
        user: String,
        versionStr: String,
        needsUpdate: Boolean
    ) {
        val accent = if (ok) Color.parseColor("#00FF88") else Color.parseColor("#FF5252")
        val subColor = if (ok) Color.parseColor("#80C7A3") else Color.parseColor("#FF9E9E")
        val bgFill = if (ok) Color.parseColor("#091A11") else Color.parseColor("#1A0909")

        textView.typeface = Typeface.MONOSPACE
        summaryView.typeface = Typeface.MONOSPACE
        textView.setTextColor(accent)
        summaryView.setTextColor(subColor)

        textView.text = if (ok) "[ ONLINE ] SHIZUKU_DAEMON" else "[ OFFLINE ] SHIZUKU_DAEMON"
        summaryView.text = if (ok) {
            val base = "> MODE: ${user.uppercase()} | VER: $versionStr"
            if (needsUpdate) {
                "$base | NEW: ${Shizuku.getLatestServiceVersion()}.${ShizukuApiConstants.SERVER_PATCH_VERSION}"
            } else {
                base
            }
        } else {
            "> AWAITING ADB / ROOT HANDSHAKE..."
        }
        summaryView.visibility = View.VISIBLE

        iconView.imageTintList = ColorStateList.valueOf(accent)
        val pad = dp(context, 8)
        iconView.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, 4).toFloat()
            setColor(bgFill)
            setStroke(dp(context, 1), accent)
        }
        iconView.setPadding(pad, pad, pad, pad)

        (itemView as? MaterialCardView)?.apply {
            setCardBackgroundColor(bgFill)
            strokeColor = accent
            strokeWidth = dp(context, 1)
        }
    }

    private fun bindNothingStyle(
        context: Context,
        ok: Boolean,
        user: String,
        versionStr: String,
        needsUpdate: Boolean
    ) {
        val nothingRed = Color.parseColor("#D71921")
        val borderColor = if (ok) nothingRed else Color.parseColor("#33FFFFFF")

        textView.text = if (ok) "●  SHIZUKU RUNNING" else "○  SHIZUKU STOPPED"
        textView.setTextColor(Color.WHITE)

        summaryView.text = if (ok) {
            val base = "${user.uppercase()}  ·  VERSION $versionStr"
            if (needsUpdate) {
                "$base  ·  UPDATE ${Shizuku.getLatestServiceVersion()}.${ShizukuApiConstants.SERVER_PATCH_VERSION}"
            } else {
                base
            }
        } else {
            "SERVICE INACTIVE"
        }
        summaryView.setTextColor(if (ok) Color.parseColor("#D0D0D0") else Color.parseColor("#888888"))
        summaryView.visibility = View.VISIBLE

        val pad = dp(context, 8)
        iconView.imageTintList = ColorStateList.valueOf(if (ok) Color.WHITE else Color.parseColor("#9E9E9E"))
        iconView.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (ok) nothingRed else Color.parseColor("#181818"))
            if (!ok) {
                setStroke(dp(context, 1), Color.parseColor("#4DFFFFFF"))
            }
        }
        iconView.setPadding(pad, pad, pad, pad)

        (itemView as? MaterialCardView)?.apply {
            setCardBackgroundColor(Color.parseColor("#0D0D0D"))
            strokeColor = borderColor
            strokeWidth = dp(context, 1)
        }
    }

    private fun bindBentoHeroCard(context: Context, ok: Boolean) {
        val card = itemView as? MaterialCardView ?: return
        if (ok) {
            val bg = resolveAttrColor(context, R.attr.colorPrimaryContainer)
            val fg = resolveAttrColor(context, R.attr.colorOnPrimaryContainer)
            if (bg != 0) card.setCardBackgroundColor(bg)
            if (fg != 0) {
                textView.setTextColor(fg)
                summaryView.setTextColor(fg)
                summaryView.alpha = 0.85f
            }
        } else {
            val bg = resolveAttrColor(context, R.attr.colorSurfaceContainerLow)
            val fg = resolveAttrColor(context, R.attr.colorOnSurface)
            val fgSub = resolveAttrColor(context, R.attr.colorOnSurfaceVariant)
            if (bg != 0) card.setCardBackgroundColor(bg)
            if (fg != 0) textView.setTextColor(fg)
            if (fgSub != 0) {
                summaryView.setTextColor(fgSub)
                summaryView.alpha = 1f
            }
        }
    }

    private fun bindGlassHeroCard(context: Context, ok: Boolean) {
        val accent = if (ok) Color.parseColor("#80D8FF") else Color.parseColor("#FF8A80")
        val border = if (ok) Color.parseColor("#6680D8FF") else Color.parseColor("#66FF8A80")
        iconView.imageTintList = ColorStateList.valueOf(accent)
        (itemView as? MaterialCardView)?.apply {
            setCardBackgroundColor(Color.parseColor("#29FFFFFF"))
            strokeColor = border
            strokeWidth = dp(context, 1)
        }
    }

    private fun resolveAttrColor(context: Context, attr: Int): Int {
        val tv = TypedValue()
        return if (context.theme.resolveAttribute(attr, tv, true)) tv.data else 0
    }

    private fun dp(context: Context, value: Int): Int {
        return (value * context.resources.displayMetrics.density).toInt()
    }
}
