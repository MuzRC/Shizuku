package moe.shizuku.manager.home

import android.app.NotificationManager
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.Process
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbPairingService
import moe.shizuku.manager.app.AppBarActivity
import moe.shizuku.manager.app.SnackbarHelper
import moe.shizuku.manager.app.ThemeHelper
import moe.shizuku.manager.databinding.AboutDialogBinding
import moe.shizuku.manager.databinding.HomeActivityBinding
import moe.shizuku.manager.ktx.toHtml
import moe.shizuku.manager.management.AppsViewModel
import moe.shizuku.manager.settings.SettingsActivity
import moe.shizuku.manager.utils.AppIconCache
import moe.shizuku.manager.utils.ConnectionLogManager
import moe.shizuku.manager.utils.CustomTabsHelper
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.UpdateHelper
import rikka.core.ktx.unsafeLazy
import rikka.lifecycle.Status
import rikka.recyclerview.addEdgeSpacing
import rikka.recyclerview.addItemSpacing
import rikka.recyclerview.fixEdgeEffect
import rikka.shizuku.Shizuku

abstract class HomeActivity : AppBarActivity() {

    private val homeModel: HomeViewModel by viewModels()
    private val appsModel: AppsViewModel by viewModels()
    private val adapter by unsafeLazy { HomeAdapter(homeModel, appsModel, lifecycleScope) }

    private val stateListener: (ShizukuStateMachine.State) -> Unit = {
        if (ShizukuStateMachine.isRunning()) {
            checkServerStatus()
            appsModel.load()
        } else if (ShizukuStateMachine.isDead()) {
            checkServerStatus()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ConnectionLogManager.ensureDiagnosticsInitialized()

        val uiStyle = ThemeHelper.getUiStyle()
        val binding = HomeActivityBinding.inflate(layoutInflater, rootView, true)

        homeModel.serviceStatus.observe(this) {
            if (it.status == Status.SUCCESS) {
                val status = homeModel.serviceStatus.value?.data ?: return@observe
                adapter.updateData()
                ShizukuSettings.setLastLaunchMode(if (status.uid == 0) ShizukuSettings.LaunchMethod.ROOT else ShizukuSettings.LaunchMethod.ADB)
            }
        }

        homeModel.shouldShowRebootDialog.observe(this) { shouldShow ->
            if (shouldShow) showExitDialog(
                getString(R.string.home_dialog_reboot_required_title),
                getString(R.string.home_dialog_reboot_required_message)
            )
        }

        homeModel.shouldShowUninstallDialog.observe(this) { shouldShow ->
            if (shouldShow) showExitDialog(
                getString(R.string.home_dialog_duplicate_app_detected_title),
                getString(R.string.home_dialog_duplicate_app_detected_message)
            )
        }

        homeModel.shouldShowBatteryOptimizationSnackbar.observe(this) { shouldShow ->
            if (shouldShow) SnackbarHelper.show(
                this,
                binding.root,
                msg = getString(R.string.snackbar_battery_optimization_home),
                duration = Snackbar.LENGTH_INDEFINITE,
                actionText = getString(R.string.snackbar_action_fix),
                action = { SettingsHelper.requestIgnoreBatteryOptimizations(this, null) }
            )
        }
        homeModel.checkBatteryOptimization()

        appsModel.grantedCount.observe(this) {
            if (it.status == Status.SUCCESS) {
                adapter.updateData()
            }
        }

        lifecycleScope.launch {
            if (UpdateHelper.isCheckForUpdatesEnabled() && UpdateHelper.isNewUpdateAvailable()) {
                SnackbarHelper.show(
                    this@HomeActivity,
                    binding.root,
                    msg = getString(R.string.snackbar_update_available),
                    duration = Snackbar.LENGTH_INDEFINITE,
                    actionText = getString(R.string.snackbar_action_update),
                    action = {
                        lifecycleScope.launch {
                            UpdateHelper.update()
                        }
                    }
                )
                UpdateHelper.updateLastPromptedVersion()
            }
        }

        val recyclerView = binding.list
        val isBento = uiStyle == ThemeHelper.UI_STYLE_BENTO
        if (isBento) {
            val spanCount = 2
            val gridLayoutManager = GridLayoutManager(this, spanCount)
            gridLayoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {
                    return adapter.getSpanSize(position, spanCount)
                }
            }
            recyclerView.layoutManager = gridLayoutManager
        }

        if (isBento || uiStyle == ThemeHelper.UI_STYLE_NOTHING) {
            recyclerView.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(view: View) {
                    val holder = recyclerView.getChildViewHolder(view) ?: return
                    when (uiStyle) {
                        ThemeHelper.UI_STYLE_BENTO -> applyBentoTileLayout(view, holder.itemId)
                        ThemeHelper.UI_STYLE_NOTHING -> applyNothingAccentButton(view, holder.itemId)
                    }
                }

                override fun onChildViewDetachedFromWindow(view: View) = Unit
            })
        }

        recyclerView.adapter = adapter
        recyclerView.fixEdgeEffect()

        val cardSpacing = resources.getDimension(R.dimen.card_spacing)
        val marginHorizontal = resources.getDimension(R.dimen.margin_horizontal)
        val marginVertical = resources.getDimension(R.dimen.margin_vertical)

        val itemSpacing = cardSpacing / 2f
        val edgeSpacingH = if (isBento) (marginHorizontal - itemSpacing).coerceAtLeast(0f) else marginHorizontal
        val edgeSpacingV = marginVertical - itemSpacing

        if (isBento) {
            recyclerView.addItemSpacing(top = itemSpacing, bottom = itemSpacing, left = itemSpacing, right = itemSpacing)
        } else {
            recyclerView.addItemSpacing(top = itemSpacing, bottom = itemSpacing)
        }
        recyclerView.addEdgeSpacing(top = edgeSpacingV, bottom = edgeSpacingV, left = edgeSpacingH, right = edgeSpacingH)

        ShizukuStateMachine.addListener(stateListener)
    }

    /**
     * Converts half-width Bento tiles to a clean vertical layout (icon on top, full-width title & text below)
     * so words never wrap awkwardly inside 2-column cards.
     */
    private fun applyBentoTileLayout(cardView: View, itemId: Long) {
        val inner = (cardView as? ViewGroup)?.getChildAt(0) as? LinearLayout ?: return
        when (itemId) {
            HomeAdapter.ID_APPS, HomeAdapter.ID_TERMINAL -> {
                inner.orientation = LinearLayout.VERTICAL
                inner.gravity = Gravity.START
                val textContainer = inner.getChildAt(1) as? LinearLayout
                if (textContainer != null) {
                    val lp = textContainer.layoutParams as? LinearLayout.LayoutParams
                    if (lp != null) {
                        lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                        lp.marginStart = 0
                        lp.topMargin = dp(12)
                        textContainer.layoutParams = lp
                    }
                }
                inner.findViewById<TextView>(android.R.id.text1)?.apply {
                    textSize = 14f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
                inner.findViewById<TextView>(android.R.id.text2)?.apply {
                    textSize = 12f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
            }
            HomeAdapter.ID_CONNECTION_LOG, HomeAdapter.ID_AUTOMATION -> {
                val header = inner.getChildAt(0) as? LinearLayout
                if (header != null) {
                    header.orientation = LinearLayout.VERTICAL
                    header.gravity = Gravity.START
                    val titleView = header.getChildAt(1) as? TextView
                    if (titleView != null) {
                        val lp = titleView.layoutParams as? LinearLayout.LayoutParams
                        if (lp != null) {
                            lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                            lp.weight = 0f
                            lp.marginStart = 0
                            lp.topMargin = dp(10)
                            titleView.layoutParams = lp
                        }
                        titleView.textSize = 14f
                        titleView.maxLines = 2
                        titleView.ellipsize = TextUtils.TruncateAt.END
                    }
                }
                for (i in 1 until inner.childCount) {
                    val child = inner.getChildAt(i)
                    when (child) {
                        is MaterialButton -> {
                            val lp = child.layoutParams
                            if (lp != null) {
                                lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                                child.layoutParams = lp
                            }
                            child.textSize = 12f
                            child.maxLines = 1
                            child.ellipsize = TextUtils.TruncateAt.END
                            child.iconPadding = dp(6)
                            child.setPadding(dp(10), child.paddingTop, dp(10), child.paddingBottom)
                        }
                        is TextView -> {
                            child.textSize = 12f
                            child.maxLines = 3
                            child.ellipsize = TextUtils.TruncateAt.END
                        }
                    }
                }
            }
        }
    }

    /**
     * Highlights primary Start action button in signature Nothing red (#D71921).
     */
    private fun applyNothingAccentButton(cardView: View, itemId: Long) {
        if (itemId == HomeAdapter.ID_START_WADB || itemId == HomeAdapter.ID_START_ROOT) {
            val startBtn = cardView.findViewById<MaterialButton>(android.R.id.button1) ?: return
            startBtn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#D71921"))
            startBtn.setTextColor(Color.WHITE)
            startBtn.iconTint = ColorStateList.valueOf(Color.WHITE)
            startBtn.strokeWidth = 0
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent?.let {
            val showDialog = it.getBooleanExtra(HomeActivity.EXTRA_SHOW_PAIRING_DIALOG, false)
            if (showDialog) showAccessibilityDialog()

            val startWadb = it.getBooleanExtra(HomeActivity.EXTRA_START_SERVICE_VIA_WADB, false)
            if (startWadb) {
                ConnectionLogManager.recordStartTrigger("PAIRING_NOTIF", "Start requested via pairing notification")
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(AdbPairingService.NOTIFICATION_ID)
                StartWirelessAdbViewHolder.start(this, lifecycleScope)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        checkServerStatus()
        appsModel.load()
        adapter.updateData()
    }

    override fun onPause() {
        super.onPause()
        SnackbarHelper.dismiss()
    }

    private fun showExitDialog(title: String, message: String) {
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.home_dialog_button_exit, null)
            .setOnDismissListener {
                this.finishAffinity()
            }
            .create()

        dialog.setCanceledOnTouchOutside(false)
        dialog.show()
    }

    private fun checkServerStatus() {
        homeModel.reload()
    }

    override fun onDestroy() {
        ShizukuStateMachine.removeListener(stateListener)
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_about -> {
                val binding = AboutDialogBinding.inflate(LayoutInflater.from(this), null, false)
                binding.sourceCode.movementMethod = LinkMovementMethod.getInstance()
                binding.sourceCode.text = getString(
                    R.string.about_view_source_code,
                    "<b><a href=\"https://github.com/thedjchi/Shizuku\">GitHub</a></b>"
                ).toHtml()
                binding.icon.setImageBitmap(
                    AppIconCache.getOrLoadBitmap(
                        this,
                        applicationInfo,
                        Process.myUid() / 100000,
                        resources.getDimensionPixelOffset(R.dimen.default_app_icon_size)
                    )
                )
                binding.versionName.text = packageManager.getPackageInfo(packageName, 0).versionName

                binding.btnUpdate.setOnClickListener {
                    lifecycleScope.launch {
                        UpdateHelper.checkAndInstallUpdates()
                    }
                }

                binding.btnDonate.setOnClickListener {
                    CustomTabsHelper.launchUrlOrCopy(this, "https://www.buymeacoffee.com/thedjchi")
                }

                val dialog = MaterialAlertDialogBuilder(this)
                    .setView(binding.root)
                    .create()

                binding.btnClose.setOnClickListener {
                    dialog.dismiss()
                }

                dialog.show()
                true
            }
            R.id.action_stop -> {
                if (ShizukuStateMachine.isRunning()) {
                    MaterialAlertDialogBuilder(this)
                        .setMessage(R.string.dialog_stop_message)
                        .setPositiveButton(android.R.string.ok) { _: DialogInterface?, _: Int ->
                            ConnectionLogManager.recordStopTrigger("HOME_STOP_BUTTON", "User tapped Stop Shizuku in menu")
                            ShizukuStateMachine.set(ShizukuStateMachine.State.STOPPING)
                            runCatching { Shizuku.exit() }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
                true
            }
            R.id.action_settings -> {
                startActivity(Intent(this, SettingsActivity::class.java))
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    companion object {
        const val EXTRA_SHOW_PAIRING_DIALOG = "show_pairing_dialog"
        const val EXTRA_START_SERVICE_VIA_WADB = "start_service_via_wadb"
    }

}
