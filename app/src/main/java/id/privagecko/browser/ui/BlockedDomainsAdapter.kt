package id.privagecko.browser.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import id.privagecko.browser.R
import id.privagecko.browser.adblock.DomainCount
import id.privagecko.browser.databinding.ItemBlockedDomainBinding

class BlockedDomainsAdapter :
    ListAdapter<DomainCount, BlockedDomainsAdapter.ViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemBlockedDomainBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class ViewHolder(
        private val binding: ItemBlockedDomainBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: DomainCount) {
            binding.tvBlockedDomainName.text = item.domain
            binding.tvBlockedDomainCount.text = itemView.context.getString(
                R.string.item_blocked_domain_count,
                item.count
            )
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<DomainCount>() {
        override fun areItemsTheSame(oldItem: DomainCount, newItem: DomainCount): Boolean {
            return oldItem.domain == newItem.domain
        }

        override fun areContentsTheSame(oldItem: DomainCount, newItem: DomainCount): Boolean {
            return oldItem == newItem
        }
    }
}
