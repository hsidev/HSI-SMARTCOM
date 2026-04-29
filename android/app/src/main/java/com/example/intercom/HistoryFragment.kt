package com.example.intercom

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.example.intercom.databinding.FragmentHistoryBinding
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class HistoryFragment : Fragment() {

    private var _binding: FragmentHistoryBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: HistoryAdapter

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHistoryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        adapter = HistoryAdapter(requireContext())
        binding.historyList.adapter = adapter
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun refresh() {
        val b = _binding ?: return
        val items = buildItems(CallLog.entries)
        adapter.submit(items)
        val empty = items.isEmpty()
        b.historyEmpty.visibility = if (empty) View.VISIBLE else View.GONE
        b.historyList.visibility = if (empty) View.GONE else View.VISIBLE
    }

    private fun buildItems(entries: List<CallLog.Entry>): List<Item> {
        if (entries.isEmpty()) return emptyList()
        val today = startOfDay(System.currentTimeMillis())
        val yesterday = today - 24L * 60 * 60 * 1000
        val byBucket = LinkedHashMap<String, MutableList<CallLog.Entry>>()
        val dateFmt = SimpleDateFormat("MMM d", Locale.getDefault())
        for (e in entries) {
            val day = startOfDay(e.timestampMs)
            val label = when (day) {
                today -> "Today"
                yesterday -> "Yesterday"
                else -> dateFmt.format(Date(day))
            }
            byBucket.getOrPut(label) { mutableListOf() }.add(e)
        }
        val out = mutableListOf<Item>()
        for ((label, group) in byBucket) {
            val firstTs = group.first().timestampMs
            out += Item.Header(label, dateFmt.format(Date(firstTs)))
            group.forEach { out += Item.Call(it) }
        }
        return out
    }

    private fun startOfDay(ms: Long): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = ms
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    private sealed class Item {
        data class Header(val label: String, val date: String) : Item()
        data class Call(val entry: CallLog.Entry) : Item()
    }

    private class HistoryAdapter(private val ctx: Context) : BaseAdapter() {
        private val items = mutableListOf<Item>()
        private val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())

        fun submit(list: List<Item>) {
            items.clear(); items.addAll(list); notifyDataSetChanged()
        }

        override fun getCount(): Int = items.size
        override fun getItem(pos: Int): Any = items[pos]
        override fun getItemId(pos: Int): Long = pos.toLong()
        override fun getViewTypeCount(): Int = 2
        override fun getItemViewType(pos: Int): Int = if (items[pos] is Item.Header) 0 else 1
        override fun isEnabled(pos: Int): Boolean = items[pos] is Item.Call

        override fun getView(pos: Int, convertView: View?, parent: ViewGroup): View {
            val item = items[pos]
            return when (item) {
                is Item.Header -> bindHeader(item, convertView, parent)
                is Item.Call -> bindCall(item.entry, convertView, parent)
            }
        }

        private fun bindHeader(item: Item.Header, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: LayoutInflater.from(ctx)
                .inflate(R.layout.item_history_header, parent, false)
            v.findViewById<TextView>(R.id.headerLabel).text = item.label.uppercase()
            v.findViewById<TextView>(R.id.headerDate).text = item.date
            return v
        }

        private fun bindCall(e: CallLog.Entry, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: LayoutInflater.from(ctx)
                .inflate(R.layout.item_history_call, parent, false)
            val isMissed = e.direction == CallLog.Direction.MISSED
            val name = v.findViewById<TextView>(R.id.callName)
            name.text = e.peer
            name.setTextColor(ContextCompat.getColor(
                ctx, if (isMissed) R.color.warn else R.color.on_surface
            ))
            v.findViewById<ImageView>(R.id.callDirIcon).setImageResource(
                when (e.direction) {
                    CallLog.Direction.OUTGOING -> R.drawable.ic_call_made
                    CallLog.Direction.INCOMING -> R.drawable.ic_call_received
                    CallLog.Direction.MISSED -> R.drawable.ic_call_missed
                }
            )
            val dirLabel = when (e.direction) {
                CallLog.Direction.OUTGOING -> "Outgoing call"
                CallLog.Direction.INCOMING -> "Incoming call"
                CallLog.Direction.MISSED -> "Missed call"
            }
            val durationStr =
                if (e.durationSec > 0 && !isMissed) " · ${formatDuration(e.durationSec)}"
                else ""
            v.findViewById<TextView>(R.id.callMeta).text = "$dirLabel$durationStr"
            v.findViewById<TextView>(R.id.callTime).text = timeFmt.format(Date(e.timestampMs))
            return v
        }

        private fun formatDuration(sec: Long): String {
            val m = sec / 60
            val s = sec % 60
            return when {
                m == 0L -> "${s}s"
                s == 0L -> "${m}m"
                else -> "${m}m ${s}s"
            }
        }
    }
}
