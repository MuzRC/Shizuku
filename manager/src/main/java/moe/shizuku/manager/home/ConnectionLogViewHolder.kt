package moe.shizuku.manager.home

import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import moe.shizuku.manager.R
import moe.shizuku.manager.databinding.HomeConnectionLogBinding
import moe.shizuku.manager.databinding.HomeItemContainerBinding
import moe.shizuku.manager.log.ConnectionLogActivity
import rikka.recyclerview.BaseViewHolder
import rikka.recyclerview.BaseViewHolder.Creator

class ConnectionLogViewHolder(
    private val binding: HomeConnectionLogBinding,
    root: View,
) : BaseViewHolder<String>(root) {

    companion object {
        val CREATOR = Creator<String> { inflater: LayoutInflater, parent: ViewGroup? ->
            val outer = HomeItemContainerBinding.inflate(inflater, parent, false)
            val inner = HomeConnectionLogBinding.inflate(inflater, outer.root, true)
            ConnectionLogViewHolder(inner, outer.root)
        }
    }

    init {
        val openLog = View.OnClickListener { v ->
            val ctx = v.context
            ctx.startActivity(Intent(ctx, ConnectionLogActivity::class.java))
        }
        root.setOnClickListener(openLog)
        binding.button1.setOnClickListener(openLog)
    }

    override fun onBind() {
        val latest = data
        if (latest.isNullOrBlank()) {
            binding.text2.text = context.getString(R.string.home_connection_log_empty_summary)
        } else {
            binding.text2.text = context.getString(R.string.home_connection_log_latest, latest)
        }
    }
}
