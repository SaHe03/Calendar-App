package com.example.calendarapp

import android.graphics.Paint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.calendarapp.databinding.CalendarItemBinding
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class CalendarItemAdapter(
    private val onDeleteRequested: (CalendarItem) -> Unit,
    private val onEditRequested: (CalendarItem) -> Unit,
    private val onCompletionChanged: (CalendarItem, Boolean) -> Unit,
    private val onHabitStatusChanged: (HabitOccurrence, HabitStatus) -> Unit = { _, _ -> },
) : ListAdapter<CalendarItem, CalendarItemAdapter.ViewHolder>(ItemDiff) {

    private var expandedItemId: Long? = null

    init { stateRestorationPolicy = StateRestorationPolicy.PREVENT_WHEN_EMPTY }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(
        CalendarItemBinding.inflate(LayoutInflater.from(parent.context), parent, false),
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(getItem(position))

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it === ExpansionChanged }) {
            holder.bindExpansion(getItem(position))
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    inner class ViewHolder(private val binding: CalendarItemBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: CalendarItem) = with(binding) {
            itemCheckBox.setOnCheckedChangeListener(null)
            itemCheckBox.visibility = View.GONE
            habitStatusActions.visibility = View.GONE
            itemTextName.paintFlags = itemTextName.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
            itemDateLabel.text = formatDate(item.dateKey)

            when (item) {
                is Appointment -> {
                    val time = AppointmentTimeFormat.read(root.context).display(item.time)
                    itemTextName.text = root.context.getString(R.string.appointment_row, item.title, time)
                    itemTextNotes.text = item.notes.ifBlank { root.context.getString(R.string.no_notes) }
                }
                is PeriodLog -> {
                    val title = if (item.startsCycle && item.dateKey == item.displayDateKey) R.string.logged_cycle_start else R.string.logged_period
                    itemDateLabel.text = formatDate(item.displayDateKey)
                    itemTextName.text = root.context.getString(title, item.flow.displayName())
                    itemTextNotes.text = item.notes.ifBlank { root.context.getString(R.string.no_notes) }
                }
                is PeriodPrediction -> {
                    itemDateLabel.text = formatDate(item.displayDateKey)
                    itemTextName.text = root.context.getString(if (item.overdue) R.string.predicted_period_overdue else R.string.predicted_period)
                    itemTextNotes.text = root.context.getString(R.string.predicted_period_range, formatDate(item.dateKey), formatDate(item.endDateKey))
                }
                is HabitCheck -> {
                    itemTextName.text = item.habitName
                    itemTextNotes.text = frequencyText(item.frequency, item.notes)
                }
                is HabitOccurrence -> {
                    itemTextName.text = item.habit.habitName
                    itemTextNotes.text = buildString {
                        append(frequencyText(item.habit.frequency, item.habit.notes))
                        append(" · ")
                        append(when (item.status) {
                            HabitStatus.COMPLETE -> root.context.getString(R.string.habit_status_complete)
                            HabitStatus.SKIPPED -> root.context.getString(
                                if (item.automaticallySkipped) R.string.habit_status_missed else R.string.habit_status_skipped,
                            )
                            HabitStatus.UNRECORDED -> root.context.getString(R.string.habit_status_unrecorded)
                        })
                        if (item.isExpected) append(" · ${root.context.getString(R.string.expected_on, formatDate(item.expectedDateKey))}")
                    }
                    habitStatusActions.visibility = View.VISIBLE
                }
                is Todo -> {
                    itemTextName.text = item.title
                    itemTextNotes.text = item.notes.ifBlank { root.context.getString(R.string.no_notes) }
                    itemCheckBox.visibility = View.VISIBLE
                    itemCheckBox.isChecked = item.isComplete
                    if (item.isComplete) itemTextName.paintFlags = itemTextName.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                }
            }

            val editable = item !is PeriodPrediction
            bindExpansion(item)
            root.setOnClickListener {
                if (!editable) return@setOnClickListener
                val old = expandedItemId
                expandedItemId = if (expandedItemId == item.id) null else item.id
                if (old != item.id) old?.let(::notifyById)
                bindExpansion(item)
            }
            itemEditButton.setOnClickListener { expandedItemId = null; onEditRequested(item) }
            itemDeleteButton.setOnClickListener {
                expandedItemId = null
                bindExpansion(item)
                onDeleteRequested(item)
            }
            itemCheckBox.setOnCheckedChangeListener { _, checked -> onCompletionChanged(item, checked) }
            if (item is HabitOccurrence) {
                habitCompleteButton.setOnClickListener { onHabitStatusChanged(item, HabitStatus.COMPLETE) }
                habitSkipButton.setOnClickListener { onHabitStatusChanged(item, HabitStatus.SKIPPED) }
                habitClearButton.setOnClickListener { onHabitStatusChanged(item, HabitStatus.UNRECORDED) }
            }
        }

        fun bindExpansion(item: CalendarItem) = with(binding) {
            val expanded = expandedItemId == item.id && item !is PeriodPrediction
            itemEditButton.visibility = if (expanded) View.VISIBLE else View.GONE
            itemDeleteButton.visibility = if (expanded) View.VISIBLE else View.GONE
        }

        private fun frequencyText(frequency: Int, notes: String): String {
            val frequencyLabel = if (frequency == 1) binding.root.context.getString(R.string.every_day) else {
                binding.root.resources.getQuantityString(R.plurals.every_n_days, frequency, frequency)
            }
            return if (notes.isBlank()) frequencyLabel else "$frequencyLabel · $notes"
        }
    }

    private fun notifyById(id: Long) {
        val index = currentList.indexOfFirst { it.id == id }
        if (index >= 0) notifyItemChanged(index, ExpansionChanged)
    }

    private object ExpansionChanged

    private object ItemDiff : DiffUtil.ItemCallback<CalendarItem>() {
        override fun areItemsTheSame(oldItem: CalendarItem, newItem: CalendarItem) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: CalendarItem, newItem: CalendarItem) = oldItem == newItem
    }

    private companion object {
        val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy")
        fun formatDate(value: String): String = runCatching { LocalDate.parse(value).format(DATE_FORMAT) }.getOrDefault(value)
        fun PeriodFlowStatus.displayName() = name.lowercase().replaceFirstChar { it.uppercase() }
    }
}
