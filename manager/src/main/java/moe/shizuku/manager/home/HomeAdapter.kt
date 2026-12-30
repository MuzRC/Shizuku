package moe.shizuku.manager.home

import android.os.Build
import kotlinx.coroutines.CoroutineScope
import moe.shizuku.manager.management.AppsViewModel
import moe.shizuku.manager.utils.ConnectionLogManager
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.UserHandleCompat
import rikka.recyclerview.IdBasedRecyclerViewAdapter
import rikka.recyclerview.IndexCreatorPool
import rikka.shizuku.Shizuku

class HomeAdapter(private val homeModel: HomeViewModel, private val appsModel: AppsViewModel, private val scope: CoroutineScope) :
    IdBasedRecyclerViewAdapter(ArrayList()) {

    init {
        updateData()
        setHasStableIds(true)
    }

    companion object {

        const val ID_STATUS = 0L
        const val ID_APPS = 1L
        const val ID_TERMINAL = 2L
        const val ID_START_ROOT = 3L
        const val ID_START_WADB = 4L
        const val ID_START_ADB = 5L
        const val ID_LEARN_MORE = 6L
        const val ID_ADB_PERMISSION_LIMITED = 7L
        const val ID_AUTOMATION = 8L
        const val ID_STEALTH = 9L
        const val ID_CONNECTION_LOG = 10L
    }

    override fun onCreateCreatorPool(): IndexCreatorPool {
        return IndexCreatorPool()
    }

    /**
     * Used by Bento Grid layout mode:
     * Only clean paired cards (Apps + Terminal, Connection Log + Automation) use half-width (span 1).
     * Hero status card and multi-button/long cards span full width (spanCount).
     */
    fun getSpanSize(position: Int, spanCount: Int): Int {
        if (spanCount <= 1 || position < 0 || position >= itemCount) {
            return 1
        }
        return when (getItemId(position)) {
            ID_APPS,
            ID_TERMINAL,
            ID_CONNECTION_LOG,
            ID_AUTOMATION -> 1
            else -> spanCount
        }
    }

    fun updateData() {
        val status = homeModel.serviceStatus.value?.data ?: return
        val grantedCount = appsModel.grantedCount.value?.data ?: 0
        val adbPermission = status.permission
        val running = status.isRunning
        val isPrimaryUser = UserHandleCompat.myUserId() == 0

        clear()
        addItem(ServerStatusViewHolder.CREATOR, status, ID_STATUS)

        if (adbPermission) {
            addItem(ManageAppsViewHolder.CREATOR, status to grantedCount, ID_APPS)
            addItem(TerminalViewHolder.CREATOR, status, ID_TERMINAL)
        }

        if (running && !adbPermission) {
            addItem(AdbPermissionLimitedViewHolder.CREATOR, status, ID_ADB_PERMISSION_LIMITED)
        }

        if (isPrimaryUser) {
            val rootRestart = running && status.uid == 0

            if (EnvironmentUtils.isRooted()) addItem(StartRootViewHolder.CREATOR, rootRestart, ID_START_ROOT)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ||
                EnvironmentUtils.isTelevision() ||
                EnvironmentUtils.getAdbTcpPort() > 0
            ) addItem(StartWirelessAdbViewHolder.creator(scope), null, ID_START_WADB)

            addItem(StartAdbViewHolder.CREATOR, null, ID_START_ADB)
        }
        addItem(ConnectionLogViewHolder.CREATOR, ConnectionLogManager.getLatestSummaryText(), ID_CONNECTION_LOG)

        addItem(AutomationViewHolder.CREATOR, null, ID_AUTOMATION)

        addItem(StealthViewHolder.CREATOR, null, ID_STEALTH)

        addItem(LearnMoreViewHolder.CREATOR, null, ID_LEARN_MORE)
        notifyDataSetChanged()
    }
}
