package kr.receiptbook

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class EntryAdapter(private val onClick: (Entry) -> Unit) : RecyclerView.Adapter<EntryAdapter.VH>() {

    private var items: List<Entry> = emptyList()

    fun submit(list: List<Entry>) {
        items = list
        notifyDataSetChanged()
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val store: TextView = v.findViewById(R.id.itemStore)
        val sub: TextView = v.findViewById(R.id.itemSub)
        val amount: TextView = v.findViewById(R.id.itemAmount)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_entry, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val e = items[position]
        h.store.text = e.store
        val md = e.date.substring(5).replace("-", ".")
        h.sub.text = if (e.memo.isBlank()) "$md · ${e.category}" else "$md · ${e.category} · ${e.memo}"
        h.amount.text = Money.format(e.amount)
        h.itemView.setOnClickListener { onClick(e) }
    }
}

object Money {
    private val nf = java.text.NumberFormat.getNumberInstance(java.util.Locale.KOREA)
    fun format(v: Long) = nf.format(v) + "원"
}
