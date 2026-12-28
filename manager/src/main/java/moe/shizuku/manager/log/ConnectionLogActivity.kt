package moe.shizuku.manager.log

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import moe.shizuku.manager.R
import moe.shizuku.manager.app.AppBarActivity
import moe.shizuku.manager.databinding.ConnectionLogActivityBinding
import moe.shizuku.manager.databinding.ConnectionLogItemBinding
import moe.shizuku.manager.utils.ConnectionLogManager
import moe.shizuku.manager.utils.ConnectionLogManager.Category
import moe.shizuku.manager.utils.ConnectionLogManager.LogEntry
import rikka.core.util.ClipboardUtils

class ConnectionLogActivity : AppBarActivity() {

    private enum class Filter {
        ALL,
        START_STOP,
        STATUS,
        ERRORS
    }

    private lateinit var binding: ConnectionLogActivityBinding
    private val adapter = ConnectionLogAdapter { entry ->
        ClipboardUtils.put(this, entry.toReadableLine())
        Toast.makeText(this, R.string.toast_copied_to_clipboard, Toast.LENGTH_SHORT).show()
    }

    private var currentFilter = Filter.ALL
    private var displayedEntries: List<LogEntry> = emptyList()

    private val logListener: () -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                reloadLogs()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        ConnectionLogManager.ensureDiagnosticsInitialized()

        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.connection_log_title)

        binding = ConnectionLogActivityBinding.inflate(layoutInflater, rootView, true)

        binding.recyclerLog.layoutManager = LinearLayoutManager(this)
        binding.recyclerLog.adapter = adapter

        binding.chipGroupFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: R.id.chipAll
            currentFilter = when (id) {
                R.id.chipStartStop -> Filter.START_STOP
                R.id.chipStatus -> Filter.STATUS
                R.id.chipErrors -> Filter.ERRORS
                else -> Filter.ALL
            }
            reloadLogs()
        }

        binding.btnRefresh.setOnClickListener {
            reloadLogs()
            Toast.makeText(this, R.string.connection_log_refreshed, Toast.LENGTH_SHORT).show()
        }

        binding.btnCopy.setOnClickListener {
            if (displayedEntries.isEmpty()) {
                Toast.makeText(this, R.string.connection_log_empty_short, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val header = "# Current snapshot: ${ConnectionLogManager.buildSystemSnapshot()}\n"
            val text = header + displayedEntries.joinToString("\n") { it.toReadableLine() }
            ClipboardUtils.put(this, text)
            Toast.makeText(this, R.string.toast_copied_to_clipboard, Toast.LENGTH_SHORT).show()
        }

        binding.btnExport.setOnClickListener {
            if (displayedEntries.isEmpty()) {
                Toast.makeText(this, R.string.connection_log_empty_short, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            runCatching {
                val file = ConnectionLogManager.exportToCacheFile(this, displayedEntries)
                val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, getString(R.string.connection_log_title))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, getString(R.string.connection_log_action_export)))
            }.onFailure {
                Toast.makeText(
                    this,
                    getString(R.string.connection_log_export_failed, it.message ?: it.javaClass.simpleName),
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        binding.btnClear.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.connection_log_clear_confirm_title)
                .setMessage(R.string.connection_log_clear_confirm_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    ConnectionLogManager.clear()
                    reloadLogs()
                    Toast.makeText(this, R.string.connection_log_cleared, Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        reloadLogs()
    }

    override fun onStart() {
        super.onStart()
        ConnectionLogManager.addListener(logListener)
        reloadLogs()
    }

    override fun onStop() {
        ConnectionLogManager.removeListener(logListener)
        super.onStop()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun reloadLogs() {
        binding.txtLiveState.text = getString(
            R.string.connection_log_live_state,
            ConnectionLogManager.buildSystemSnapshot()
        )

        val all = ConnectionLogManager.getEntries()
        val filtered = when (currentFilter) {
            Filter.ALL -> all
            Filter.START_STOP -> all.filter { it.isStartOrStopRelated() }
            Filter.STATUS -> all.filter { it.category == Category.STATUS }
            Filter.ERRORS -> all.filter { it.category == Category.ERROR }
        }

        displayedEntries = filtered
        adapter.submitList(filtered)

        binding.txtCount.text = getString(R.string.connection_log_count, filtered.size, all.size)
        val isEmpty = filtered.isEmpty()
        binding.txtEmpty.visibility = if (isEmpty) View.VISIBLE else View.GONE
        binding.recyclerLog.visibility = if (isEmpty) View.GONE else View.VISIBLE
    }

    private class ConnectionLogAdapter(
        private val onItemClick: (LogEntry) -> Unit
    ) : RecyclerView.Adapter<ConnectionLogAdapter.LogViewHolder>() {

        private val items = mutableListOf<LogEntry>()

        fun submitList(newItems: List<LogEntry>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): LogViewHolder {
            val binding = ConnectionLogItemBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return LogViewHolder(binding)
        }

        override fun onBindViewHolder(holder: LogViewHolder, position: Int) {
            holder.bind(items[position])
        }

        override fun getItemCount(): Int = items.size

        inner class LogViewHolder(
            private val binding: ConnectionLogItemBinding
        ) : RecyclerView.ViewHolder(binding.root) {

            fun bind(entry: LogEntry) {
                val ctx = binding.root.context
                val color = when (entry.category) {
                    Category.START -> Color.parseColor("#2E7D32")
                    Category.STOP -> Color.parseColor("#EF6C00")
                    Category.STATUS -> Color.parseColor("#1976D2")
                    Category.ERROR -> Color.parseColor("#D32F2F")
                }

                binding.txtEvent.text = "${entry.category.name} • ${entry.event}"
                binding.txtEvent.setTextColor(color)
                binding.txtTimestamp.text = entry.timestamp
                binding.txtSource.text = ctx.getString(R.string.connection_log_trigger_label, entry.source)
                binding.txtDetail.text = entry.detail

                binding.root.setOnClickListener {
                    onItemClick(entry)
                }
            }
        }
    }
}
