package com.sesameware.smartyard_oem.ui.main.address.cctv_video.detail.arhive

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.children
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.navigation.NavController
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import com.kizitonwose.calendarview.model.CalendarMonth
import com.kizitonwose.calendarview.ui.MonthHeaderFooterBinder
import com.kizitonwose.calendarview.ui.ViewContainer
import com.kizitonwose.calendarview.utils.yearMonth
import com.sesameware.smartyard_oem.R
import com.sesameware.smartyard_oem.databinding.FragmentCctvArchiveTabCalendarBinding
import com.sesameware.smartyard_oem.daysOfWeekFromLocale
import com.sesameware.smartyard_oem.setTextColorRes
import com.sesameware.smartyard_oem.ui.applyBottomNavInsetsToPadding
import com.sesameware.smartyard_oem.ui.main.address.cctv_video.AvailableRange
import com.sesameware.smartyard_oem.ui.main.address.cctv_video.CCTVDetailFragmentDirections
import com.sesameware.smartyard_oem.ui.main.address.cctv_video.detail.CalendarDayBinder
import org.koin.androidx.viewmodel.ext.android.sharedStateViewModel
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.threeten.bp.LocalDate
import org.threeten.bp.YearMonth
import org.threeten.bp.format.DateTimeFormatter
import timber.log.Timber
import java.util.Locale

class CCTVArchiveTabCalendarFragment : Fragment() {
    private var _binding: FragmentCctvArchiveTabCalendarBinding? = null
    private val binding get() = _binding!!

    private lateinit var rangeDays: ClosedRange<LocalDate>
    private var currentYearMonth = YearMonth.now()
    private var minYearMonth = currentYearMonth
    private var maxYearMonth = currentYearMonth

    private val titleSameYearFormatter = DateTimeFormatter.ofPattern("MMMM yyyy")
    private val titleFormatter = DateTimeFormatter.ofPattern("MMM yyyy")

    private val mViewModel: CCTVArchiveTabCalendarViewModel by viewModel()

    private val args: CCTVArchiveTabCalendarFragmentArgs by navArgs()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View  {
        _binding = FragmentCctvArchiveTabCalendarBinding.inflate(inflater, container, false)
        binding.root.applyBottomNavInsetsToPadding()
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        Timber.d("debug_dmm __onViewCreated")
        mViewModel.loadPeriod(args.selectedCamera.id)
        mViewModel.closedRangeCalendar.observe(viewLifecycleOwner) {
            refreshArchiveCalendar()
        }
    }

    private fun scrollToMonth(plus: Boolean) {
        currentYearMonth = if (plus) {
            currentYearMonth.plusMonths(1)
        } else {
            currentYearMonth.minusMonths(1)
        }

        binding.archiveCalendar.scrollToMonth(currentYearMonth)
    }

    private fun updateModButtons(yearMonth: YearMonth) {
        if (yearMonth <= minYearMonth) {
            binding.monthBack.visibility = View.INVISIBLE
        } else {
            binding.monthBack.visibility = View.VISIBLE
        }
        if (yearMonth >= maxYearMonth) {
            binding.monthForward.visibility = View.INVISIBLE
        } else {
            binding.monthForward.visibility = View.VISIBLE
        }

        currentYearMonth = yearMonth
    }

    private fun clickOnDate(date: LocalDate) {
//        if (rangeDays.contains(date) && isDateInAvailableRanges(date, mCCTVViewModel.availableRanges)) {
//            selectDate(date)
//            (parentFragment as CCTVDetailFragment).navigateToCCTVTrimmerFragment(date)
//        }
        if (rangeDays.contains(date)) {
            val ranges = mViewModel.availableRangesForDate(date)
            if (ranges.isEmpty()) return

            selectDate(date)
            navigateToCCTVArchivePlayerFragment(date, ranges)
        }
    }

    private fun navigateToCCTVArchivePlayerFragment(chosenDate: LocalDate, dayRanges: List<AvailableRange>) {
        val action = CCTVDetailFragmentDirections
            .actionCCTVDetailFragmentToCCTVArchivePlayerFragment(
                args.selectedCamera,
                chosenDate,
                dayRanges.toTypedArray()
            )

        findGlobalNavController().navigate(action)
    }

    private fun refreshArchiveCalendar() {
        rangeDays = mViewModel.startDate.rangeTo(mViewModel.endDate)
        val daysOfWeek = daysOfWeekFromLocale()
        minYearMonth = mViewModel.startDate.yearMonth
        maxYearMonth = mViewModel.endDate.yearMonth
        currentYearMonth = maxYearMonth

        binding.archiveCalendar.setup(
            minYearMonth,
            maxYearMonth,
            daysOfWeek.first()
        )
        binding.monthBack.setOnClickListener {
            scrollToMonth(false)
        }
        binding.monthForward.setOnClickListener {
            scrollToMonth(true)
        }
        binding.archiveCalendar.dayBinder = CalendarDayBinder(
            today = mViewModel.endDate,
            rangeDays = rangeDays,
            availableRanges = mViewModel.availableRanges,
            notifyDate = { old, new ->
                old?.let {
                    binding.archiveCalendar.notifyDateChanged(it)
                }
                binding.archiveCalendar.notifyDateChanged(new)
            },
            clickOnDate = this::clickOnDate
        )

        binding.archiveCalendar.monthScrollListener = { calendarMonth ->
            updateModButtons(calendarMonth.yearMonth)
            binding.monthTitle.text = if (calendarMonth.year == mViewModel.endDate.year) {
                titleSameYearFormatter.format(calendarMonth.yearMonth)
                    .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
            } else {
                titleFormatter.format(calendarMonth.yearMonth)
                    .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
            }
        }

        class MonthViewContainer(view: View) : ViewContainer(view) {
            val legendLayout = view.findViewById<LinearLayout>(R.id.legendLayout)
        }
        binding.archiveCalendar.monthHeaderBinder = object : MonthHeaderFooterBinder<MonthViewContainer> {
            override fun create(view: View) = MonthViewContainer(view)
            override fun bind(container: MonthViewContainer, month: CalendarMonth) {
                // Setup each header day text if we have not done that already.
                if (container.legendLayout.tag == null) {
                    container.legendLayout.tag = month.yearMonth
                    container.legendLayout.children.map { it as TextView }
                        .forEachIndexed { _, tv ->
                            // tv.text = daysOfWeek[index].name.first().toString()
                            tv.setTextColorRes(R.color.accent)
                        }
                }
            }
        }
        binding.archiveCalendar.notifyCalendarChanged()
        binding.archiveCalendar.scrollToMonth(currentYearMonth)
    }

    private fun selectDate(date: LocalDate) {
        (binding.archiveCalendar.dayBinder as CalendarDayBinder).selectDate(date)
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }
}

/**
 * Временный метод для перехода из табов в глобальный граф.
 * TODO: Удалить функцию и заменить на обычный findNavController(), когда табы будут удалены.
 */
fun Fragment.findGlobalNavController(): NavController {
    // Поднимаемся над NavHostFragment к родительскому CCTVDetailFragment
    return requireParentFragment().requireParentFragment().findNavController()
}
