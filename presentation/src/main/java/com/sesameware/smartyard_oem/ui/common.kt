package com.sesameware.smartyard_oem.ui

import android.app.Activity
import android.app.Activity.RESULT_OK
import android.app.DatePickerDialog
import android.app.Dialog
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.TimePickerDialog
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.Intent.ACTION_VIEW
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BlendMode.SRC_ATOP
import android.graphics.BlendModeColorFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff.Mode
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build.VERSION
import android.os.Build.VERSION_CODES
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.text.Spanned
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.webkit.WebView
import android.widget.DatePicker
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TimePicker
import android.widget.Toast
import androidx.annotation.ColorRes
import androidx.annotation.DimenRes
import androidx.annotation.DrawableRes
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.constraintlayout.widget.Group
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.createBitmap
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.marginBottom
import androidx.core.view.updateMargins
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.navigation.NavController
import androidx.navigation.NavGraph
import androidx.navigation.fragment.FragmentNavigator
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.karumi.dexter.Dexter
import com.karumi.dexter.MultiplePermissionsReport
import com.karumi.dexter.PermissionToken
import com.karumi.dexter.listener.PermissionRequest
import com.karumi.dexter.listener.multi.MultiplePermissionsListener
import com.sesameware.data.Crashlytics
import com.sesameware.data.DataModule
import com.sesameware.data.prefs.PreferenceStorage
import com.sesameware.domain.model.PushCallData
import com.sesameware.domain.utils.listenerEmpty
import com.sesameware.domain.utils.listenerGeneric
import com.sesameware.smartyard_oem.MessagingService
import com.sesameware.smartyard_oem.R
import com.sesameware.smartyard_oem.ui.call.IncomingCallActivity
import com.sesameware.smartyard_oem.ui.call.IncomingCallActivity.Companion.NOTIFICATION_ID
import com.sesameware.smartyard_oem.ui.call.IncomingCallActivity.Companion.PUSH_DATA
import com.sesameware.smartyard_oem.ui.main.BottomNavProvider
import com.sesameware.smartyard_oem.ui.show_event.ShowEventActivity
import com.sesameware.smartyard_oem.ui.widget.WidgetProvider
import org.threeten.bp.LocalDate
import org.threeten.bp.LocalDateTime
import org.threeten.bp.LocalTime
import org.threeten.bp.ZoneId
import org.threeten.bp.ZoneOffset
import org.threeten.bp.ZonedDateTime
import timber.log.Timber
import java.util.regex.PatternSyntaxException

fun WebView.applyConfiguredTheme() {
    val isDark = context.resources.getBoolean(R.bool.is_webview_dark)
    val themeMode = if (isDark) "dark" else "light"

    val settings = this.settings

    if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
        WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, isDark)
    }

    if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
        val forceDarkState = if (isDark) {
            WebSettingsCompat.FORCE_DARK_ON
        } else {
            WebSettingsCompat.FORCE_DARK_OFF
        }
        WebSettingsCompat.setForceDark(settings, forceDarkState)
    }

    if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK_STRATEGY)) {
        WebSettingsCompat.setForceDarkStrategy(
            settings,
            WebSettingsCompat.DARK_STRATEGY_PREFER_WEB_THEME_OVER_USER_AGENT_DARKENING
        )
    }

    injectSmartYardThemeScript(themeMode)
}

fun WebView.injectSmartYardThemeScript(themeMode: String) {
    val js = """
        (function() {
            var theme = '$themeMode';
            if (document.documentElement) {
                document.documentElement.setAttribute('data-smartyard-theme', theme);
                document.documentElement.style.colorScheme = theme;
            }
            window.SmartYardTheme = window.SmartYardTheme || {};
            window.SmartYardTheme.current = theme;
            window.SmartYardTheme.getTheme = function() { return '$themeMode'; };
            
            var detail = { theme: theme, isDark: theme === 'dark' };
            var event;
            if (typeof CustomEvent === 'function') {
                event = new CustomEvent('smartyard:themeChanged', { detail: detail });
            } else {
                event = document.createEvent('CustomEvent');
                event.initCustomEvent('smartyard:themeChanged', false, false, detail);
            }
            window.dispatchEvent(event);
        })();
    """.trimIndent()

    evaluateJavascript(js, null)
}

fun showStandardAlert(context: Context, @StringRes msgResId: Int, callback: listenerEmpty? = null) {
    showStandardAlert(context, context.getString(msgResId), callback)
}
fun showStandardAlert(
    context: Context,
    @StringRes titleResId: Int,
    @StringRes msgResId: Int,
    @StringRes buttonResId: Int,
    callback: listenerEmpty? = null
) {
    context.run {
        AlertDialog.Builder(context, R.style.AlertDialogStyle)
            .setTitle(getString(titleResId))
            .setMessage(getString(msgResId))
            .setCancelable(true)
            .setPositiveButton(buttonResId) { _: DialogInterface?, _: Int ->
                callback?.run { this() }
            }
            .show()
    }
}

fun showStandardAlert(
    context: Context,
    title: String?,
    message: String,
    cancel: Boolean = true,
    callback: listenerEmpty? = null
) {
    AlertDialog.Builder(context, R.style.AlertDialogStyle)
        .setTitle(title)
        .setMessage(message)
        .setCancelable(cancel)
        .setPositiveButton(android.R.string.ok) { _: DialogInterface?, _: Int ->
            callback?.run { this() }
        }
        .show()
}

fun showStandardAlert(
    context: Context,
    message: String,
    callback: listenerEmpty? = null,
    cancel: Boolean = true
) {
    AlertDialog.Builder(context, R.style.AlertDialogStyle)
        .setMessage(message)
        .setCancelable(cancel)
        .setPositiveButton(android.R.string.ok) { _: DialogInterface?, _: Int ->
            callback?.run { this() }
        }
        .show()
}

class ProgressDialog {
    private var mDialog: Dialog? = null
    private val isShowing: Boolean get() = mDialog?.isShowing ?: false
    fun getView(context: Context, hidden: Boolean = false): FrameLayout {
        val progressBar = ProgressBar(context)
        val frameLayout = FrameLayout(context)
        val layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        frameLayout.layoutParams = layoutParams
        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        )
        lp.gravity = Gravity.CENTER

        progressBar.layoutParams = lp

        setColorFilter(
            progressBar.indeterminateDrawable, ContextCompat.getColor(context, R.color.brand)
        )

        frameLayout.addView(progressBar)
        frameLayout.visibility = if (hidden) View.GONE else View.VISIBLE
        return frameLayout
    }

    fun setColorFilter(drawable: Drawable, color: Int) {
        if (VERSION.SDK_INT >= VERSION_CODES.Q) {
            drawable.colorFilter = BlendModeColorFilter(color, SRC_ATOP)
        } else {
            @Suppress("DEPRECATION")
            drawable.setColorFilter(color, Mode.SRC_ATOP)
        }
    }

    fun createDialog(context: Context?): ProgressDialog {
        context?.let {
            val dialog = Dialog(it)
            dialog.window?.requestFeature(Window.FEATURE_NO_TITLE)
            dialog.setCancelable(false)

            val view = getView(it)
            dialog.window?.setContentView(view, view.layoutParams)
            dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            mDialog = dialog
            mDialog?.setCanceledOnTouchOutside(true)
        }
        return this
    }

    fun showDialog() {
        if (!isShowing) mDialog?.show()
    }

    fun dismissDialog() {
        if (isShowing) mDialog?.dismiss()
    }
}

fun firstCharacter(text: String?): String {
    return if (text != null) {
        if (text.isNotEmpty()) text.first() + "." else ""
    } else ""
}

fun openUrl(activity: Activity?, url: String) {
    activity?.startActivity(
        Intent(
            ACTION_VIEW,
            Uri.parse(url)
        )
    )
}

enum class Type(var value: String) {
    INNER("inner"),
    OUTER("outer"),
    OWNER("owner")
}

class SoundChooser {
    companion object {
        private const val RESULT_SOUND = 999
        fun getChosenTone(
            context: Context,
            type: Int,
            flatId: Int?,
            prefs: PreferenceStorage
        ): RingtoneU {
            val path = getPath(type, flatId, prefs)
            try {
                val uri = if (path != null) {
                    Uri.parse(path)
                } else {
                    if (type == RingtoneManager.TYPE_RINGTONE) {
                        Settings.System.DEFAULT_RINGTONE_URI
                    } else {
                        Settings.System.DEFAULT_NOTIFICATION_URI
                    }
                }
                return RingtoneU(uri)
            } catch (e: Throwable) {
                val crashlytics = Crashlytics.getInstance()
                crashlytics.setCustomKey("_melody_data", "flat_id = $flatId, path = ${path.orEmpty()}")
                crashlytics.recordException(e)
                crashlytics.setCustomKey("_melody_data", "")
            }

            return RingtoneU(null)
        }

        fun showSoundChooseIntent(
            fragment: Fragment,
            type: Int,
            flatId: Int?,
            prefs: PreferenceStorage
        ) {
            fragment.context?.let { context ->
                val currentTone = getChosenTone(context, type, flatId, prefs)
                val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                intent.putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, type)
                intent.putExtra(
                    RingtoneManager.EXTRA_RINGTONE_TITLE,
                    context.getString(R.string.choose_sound)
                )
                intent.putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, currentTone.uri)
                intent.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                intent.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                @Suppress("DEPRECATION")
                fragment.startActivityForResult(intent, RESULT_SOUND)
            }
        }

        fun getDataFromIntent(
            context: Context?,
            requestCode: Int,
            resultCode: Int,
            data: Intent?,
            callback: listenerGeneric<RingtoneU>
        ) {
            if (requestCode == RESULT_SOUND && resultCode == RESULT_OK) {
                data?.let {
                    @Suppress("DEPRECATION") val uri = it.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                    uri?.let {
                        context?.let {
                            callback(RingtoneU(uri))
                        }
                    }
                }
            }
        }

        private fun getPath(type: Int, flatId: Int?, prefs: PreferenceStorage): String? {
            return when {
                type == RingtoneManager.TYPE_NOTIFICATION -> prefs.notifySoundUri
                flatId != null -> prefs.addressOptions.getOption(flatId).notifySoundUri
                else -> null
            }
        }
    }

    data class RingtoneU(val uri: Uri?) {
        fun getToneTitle(context: Context): String {
            return RingtoneManager.getRingtone(context, uri)?.getTitle(context) ?: ""
        }
    }
}

fun Context.dimenToPx(@DimenRes id: Int): Int = resources.getDimensionPixelSize(id)

fun dpToPx(dp: Int): Float {
    return (dp * Resources.getSystem().displayMetrics.density)
}

fun sendCallNotification(
    data: PushCallData,
    context: Context,
    prefs: PreferenceStorage
) {
    Timber.d("debug_dmm  call sendCallNotification")
    context.run {
        val notId = prefs.notificationData.currentCallId
        val intent = Intent(this, IncomingCallActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
            putExtra(PUSH_DATA, data)
            putExtra(NOTIFICATION_ID, notId)
        }
        val pendingIntent =
            PendingIntent.getActivity(this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        val notificationBuilder = NotificationCompat.Builder(this, MessagingService.CHANNEL_CALLS_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .setColor(ContextCompat.getColor(context, R.color.brand))
            .setContentTitle(getString(R.string.call))
            .setContentText(getString(R.string.from, data.callerId))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setTimeoutAfter(30_000)
            .setWhen(System.currentTimeMillis())
            .setFullScreenIntent(pendingIntent, true)

        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = notificationBuilder.build()
        notification.flags += Notification.FLAG_INSISTENT
        notification.flags += Notification.FLAG_AUTO_CANCEL
        notificationManager.notify(notId, notification)
    }
}

fun sendEventNotification(
    title: String?,
    body: String?,
    date: String,
    imageUrl: String?,
    context: Context,
    prefs: PreferenceStorage) {
    Timber.d("debug_dmm  call sendEventNotification")

    prefs.notificationData.addInboxNotification(prefs)
    val notId = prefs.notificationData.currentInboxId

    context.run {
        val notifyIntent = Intent(this, ShowEventActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            putExtra(ShowEventActivity.EVENT_TITLE, title)
            putExtra(ShowEventActivity.EVENT_BODY, body)
            putExtra(ShowEventActivity.EVENT_DATE, date)
            putExtra(ShowEventActivity.EVENT_IMAGE_URL, imageUrl)
        }
        val pendingIntent =
            PendingIntent.getActivity(this, notId, notifyIntent,
                PendingIntent.FLAG_IMMUTABLE
            )

        val notificationBuilder = NotificationCompat.Builder(this, MessagingService.CHANNEL_INBOX_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .setColor(ContextCompat.getColor(context, R.color.brand))
            .setContentTitle(title)
            .setContentText(body)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)

        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = notificationBuilder.build()
        notificationManager.notify(notId, notification)
    }
}

fun updateAllWidget(context: Context) {
    val appWidgetManager = AppWidgetManager.getInstance(context)
    val appWidgetIds = appWidgetManager.getAppWidgetIds(
        ComponentName(
            context,
            WidgetProvider::class.java
        )
    )
    appWidgetManager.notifyAppWidgetViewDataChanged(appWidgetIds, R.id.lvList)
    Timber.tag(
        "Widget"
    ).d(
        "Update all widget"
    )
}

fun requestPermission(permissions: ArrayList<String>, context: Context, onGranted: listenerEmpty? = null, onDenied: listenerEmpty? = null) {
    Dexter.withContext(context)
        .withPermissions(permissions)
        .withListener(object : MultiplePermissionsListener {
            override fun onPermissionsChecked(report: MultiplePermissionsReport?) {
                if (report?.areAllPermissionsGranted() == true) {
                    onGranted?.invoke()
                } else {
                    onDenied?.invoke()
                }
            }

            override fun onPermissionRationaleShouldBeShown(
                request: MutableList<PermissionRequest>?,
                token: PermissionToken?
            ) {
                token?.continuePermissionRequest()
            }
        }).check()
}

fun resourceToBitmap(context: Context, drawableSrc: Int): Bitmap {
    val drawable = ResourcesCompat.getDrawable(context.resources, drawableSrc, null) as Drawable
    return drawableToBitmap(drawable)
}

private fun drawableToBitmap(vectorDrawable: Drawable): Bitmap {
    val bitmap = createBitmap(vectorDrawable.intrinsicWidth, vectorDrawable.intrinsicHeight)
    val canvas = Canvas(bitmap)
    vectorDrawable.setBounds(0, 0, canvas.width, canvas.height)
    vectorDrawable.draw(canvas)
    return bitmap
}
fun createIconWithText(
    context: Context,
    @DrawableRes bgRes: Int,
    @DrawableRes iconRes: Int,
    text: String?
): Drawable {
    val icon = ContextCompat.getDrawable(context, iconRes) as Drawable
    val bg = ContextCompat.getDrawable(context, bgRes) as Drawable
    val bitmap = Bitmap.createBitmap(bg.intrinsicWidth, bg.intrinsicHeight, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    bg.setBounds(0, 0, canvas.width, canvas.height)
    bg.draw(canvas)
    icon.let {
        val offset = 30
        val left = (canvas.width - it.intrinsicWidth) / 2
        val right = (canvas.width + it.intrinsicWidth) / 2
        val top = (canvas.height - it.intrinsicHeight) / 2 - offset
        val bottom = (canvas.height + it.intrinsicHeight) / 2 - offset
        it.setBounds(left, top, right, bottom)
        it.draw(canvas)
    }

    text?.let {
        val textPaint: Paint = Paint().apply {
            color = ResourcesCompat.getColor(context.resources, R.color.marker_tint, null)
            isAntiAlias = true
            textSize = 40f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(it, canvas.width / 2f, canvas.height / 2f + 25f, textPaint)
    }

    return BitmapDrawable(context.resources, bitmap)
}

// Marker of the map circle drawables (circle of radius 15 centred at 33,29 in a 66x66 viewport)
// with a short label in the middle of the circle instead of an icon
fun createCircleMarkerWithLabel(
    context: Context,
    @DrawableRes bgRes: Int,
    label: String
): Drawable {
    val bg = ContextCompat.getDrawable(context, bgRes) as Drawable
    val bitmap = createBitmap(bg.intrinsicWidth, bg.intrinsicHeight)
    val canvas = Canvas(bitmap)
    bg.setBounds(0, 0, canvas.width, canvas.height)
    bg.draw(canvas)

    val unit = canvas.height / 66f
    val textPaint = Paint().apply {
        color = ResourcesCompat.getColor(context.resources, R.color.on_filled, null)
        isAntiAlias = true
        typeface = Typeface.DEFAULT_BOLD
        textSize = (if (label.length > 2) 11f else 13f) * unit
        textAlign = Paint.Align.CENTER
    }
    val baseline = 29f * unit - (textPaint.ascent() + textPaint.descent()) / 2
    canvas.drawText(label, 33f * unit, baseline, textPaint)

    return BitmapDrawable(context.resources, bitmap)
}

@Suppress("NOTHING_TO_INLINE")
private inline fun <T : Enum<T>> T.toInt(): Int = this.ordinal

private inline fun <reified T : Enum<T>> Int.toEnum(): T = enumValues<T>()[this]

private const val CHANNEL_ID = "smartyard_v6_"

//Анимация: fade in, затем fade out
fun animationFadeInFadeOut(view: View?) {
    view?.apply {
        alpha = 0f
        visibility = View.VISIBLE
        animate()
            .alpha(1f)
            .setDuration(resources.getInteger(android.R.integer.config_longAnimTime).toLong())
            .withEndAction {
                animate()
                    .alpha(0f)
                    .setDuration(resources.getInteger(android.R.integer.config_longAnimTime).toLong())
                    .withEndAction {
                        visibility = View.INVISIBLE
                    }
            }
    }
}

class DatePickerFragment(
    private val selectedDate: LocalDate,
    private val timeZone: String = DataModule.serverTz,
    private val minDate: LocalDate? = null,
    private val callback: listenerGeneric<LocalDate>
) : DialogFragment(), DatePickerDialog.OnDateSetListener {

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = DatePickerDialog(requireContext(), R.style.DatePickerStyle, this,
            selectedDate.year, selectedDate.monthValue - 1, selectedDate.dayOfMonth)
        val serverMaxDate = LocalDateTime.now(ZoneId.of(timeZone))
        val localDateTime = LocalDateTime.now()
        val delta = serverMaxDate.toInstant(ZoneOffset.UTC).toEpochMilli() - localDateTime.toInstant(ZoneOffset.UTC).toEpochMilli()
        dialog.datePicker.maxDate = System.currentTimeMillis() + delta
        if (minDate != null) {
            dialog.datePicker.minDate = ZonedDateTime.of(minDate, LocalTime.of(0, 0), ZoneId.of(timeZone)).toInstant().toEpochMilli() + delta
        }
        dialog.window?.let {
            it.setBackgroundDrawableResource(R.drawable.background_dialog_large)
            val lp = it.attributes
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
            lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
            it.attributes = lp
        }
        return dialog
    }

    override fun onDateSet(view: DatePicker?, year: Int, month: Int, dayOfMonth: Int) {
        callback(LocalDate.of(year, month + 1, dayOfMonth))
    }
}

class TimePickerFragment(
    private val selectedTime: LocalTime,
    private val callback: listenerGeneric<LocalTime>) : DialogFragment(), TimePickerDialog.OnTimeSetListener {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        return TimePickerDialog(requireContext(), this, selectedTime.hour, selectedTime.minute,
            DateFormat.is24HourFormat(requireContext()))
    }
    override fun onTimeSet(view: TimePicker?, hourOfDay: Int, minute: Int) {
        callback(LocalTime.of(hourOfDay, minute))
    }
}

fun Fragment.getStatusBarHeight(): Int {
    val rect = Rect()
    requireActivity().window.decorView.getWindowVisibleDisplayFrame(rect)
    return rect.top
}

fun Context.toast(@StringRes resId: Int, long: Boolean = true) {
    val length = if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
    Toast.makeText(this, getString(resId), length).show()
}

fun Context.toast(message: String, long: Boolean = true) {
    val length = if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
    Toast.makeText(this, message, length).show()
}

fun EditText.regexInputFilter(pattern: String) {
    try {
        filters = arrayOf<InputFilter>(
            RegexInputFilter(pattern)
        )
    } catch (e: PatternSyntaxException){
        isEnabled = false
        hint = e.message
    }
}

class RegexInputFilter(private var pattern: String) : InputFilter {
    private var maxLength: Int = Int.MAX_VALUE
    init {
        // find if exists the maximum length
        try {
            val res = Regex("^.*\\{(\\d*),*(\\d*)\\}.*$").find(pattern)?.groups
            if (res?.size == 3) {
                val l = res[1]?.value ?: ""
                val r = res[2]?.value ?: ""
                if (l.isNotEmpty() && r.isNotEmpty()) {
                    maxLength = if (r.isEmpty()) {
                        l.toInt()
                    } else {
                        r.toInt()
                    }
                }
            }
        } catch (_: Exception) {

        }

        // replace regexp pattern length range with * (if it exists)
        var start = -1
        var end = -1
        for (i in pattern.length - 1 downTo 0) {
            if (pattern[i] == '}') {
                end = i
            }
            if (pattern[i] == '{') {
                start = i
            }

            if (start >= 0 && end >= 0) {
                break
            }
        }
        if (start >= 0 && end >= 0) {
            pattern = StringBuilder(pattern.removeRange(start, end + 1)).apply {
                insert(start, "*")
            }.toString()

        }
        Timber.d("debug_dmm final regex pattern = $pattern")
    }

    override fun filter(
        source: CharSequence?,
        start: Int,
        end: Int,
        dest: Spanned?,
        dstart: Int,
        dend: Int
    ): CharSequence? {
        source?.let { s ->
            return if (Regex(pattern).matches(s) && dend < maxLength) {
                null
            } else {
                ""
            }
        }

        return null
    }
}

fun String.formatPhoneWith(pattern: String): String {
    val digits = this.filter { it.isDigit() }
    var i = 0
    return buildString {
        for (char in pattern) {
            if (i >= digits.length) break
            if (char == '#') {
                append(digits[i++])
            } else {
                append(char)
                if (char == digits[i]) {
                    i++
                }
            }
        }
    }
}

private fun getWebColorString(@ColorRes id: Int, context: Context): String {
    val color = String.format("#%08x", ContextCompat.getColor(context, id) and 0xffffffff.toInt())
    return color[0] + color.substring(3..8) + color.substring(1..2)
}

fun Context.prepareNotificationHtml(html: String): String {
    val isNight = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
    val themeMode = if (isNight) "dark" else "light"

    val brand = getWebColorString(R.color.brand, this)
    val lightBg = getWebColorString(R.color.light_background, this)
    val shadedBg = getWebColorString(R.color.shaded_background, this)
    val accent = getWebColorString(R.color.accent, this)
    val noAccent = getWebColorString(R.color.no_accent, this)

    val styleInject = """
        <style id="android-injected-theme">
            :root {
                --brand: $brand !important;
                --light-background: $lightBg !important;
                --shaded-background: $shadedBg !important;
                --accent: $accent !important;
                --no-accent: $noAccent !important;
            }
            html, body {
                background-color: $shadedBg !important;
            }
        </style>
    """.trimIndent()

    var processed = html
    if (processed.contains("data-smartyard-theme", ignoreCase = true)) {
        processed = processed.replace(Regex("(?i)data-smartyard-theme=\"[^\"]*\""), "data-smartyard-theme=\"$themeMode\"")
    } else if (processed.contains("<html", ignoreCase = true)) {
        processed = processed.replaceFirst(Regex("(?i)<html([^>]*)>"), "<html data-smartyard-theme=\"$themeMode\"$1>")
    }

    processed = if (processed.contains("<head>", ignoreCase = true)) {
        processed.replaceFirst(Regex("(?i)<head>"), "<head>$styleInject")
    } else {
        "$styleInject$processed"
    }

    return processed
}

fun WebView.injectColorScheme() {
    val prefix = "javascript:document.documentElement.style.setProperty"
    val js =
        """
            $prefix('--brand', '${getWebColorString(R.color.brand, context)}');
            $prefix('--light-background', '${getWebColorString(R.color.light_background, context)}');
            $prefix('--shaded-background', '${getWebColorString(R.color.shaded_background, context)}');
            $prefix('--accent', '${getWebColorString(R.color.accent, context)}');
            $prefix('--no-accent', '${getWebColorString(R.color.no_accent, context)}');
        """.trimIndent()

    evaluateJavascript(js, null)
}

fun WebView.injectInsets(windowInsets: WindowInsetsCompat) {
    val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
    val bottomNavHeight = (context as? BottomNavProvider)?.getBottomNavHeight() ?: 0
    val extraHeight = if (bottomNavHeight > 0) bottomNavHeight else insets.bottom

    val density = resources.displayMetrics.density
    val top = (insets.top / density).toInt()
    val bottom = (extraHeight / density).toInt()
    val left = (insets.left / density).toInt()
    val right = (insets.right / density).toInt()

    val js = """
         (function() {
        const bottomInset = ${bottom};
        
        // 1. Добавляем инсеты для основной страницы
        var style = document.getElementById('android-insets-style');
        if (!style) {
            style = document.createElement('style');
            style.id = 'android-insets-style';
            if (document.head) document.head.appendChild(style);
        }
        style.innerHTML = `
            html, body {
                height: auto !important; 
                min-height: 100% !important;
            }
            body { 
                padding-top: ${top}px !important; 
                padding-bottom: ${bottom}px !important; 
                padding-left: ${left}px !important; 
                padding-right: ${right}px !important; 
                box-sizing: border-box !important; 
            }
        `;

        // 2. Функция для сдвига элементов, прижатых к низу
        function shiftFixedElement(node) {
            if (node.nodeType !== Node.ELEMENT_NODE) return;
            // Игнорируем технические теги
            if (['SCRIPT', 'STYLE', 'LINK', 'META', 'IFRAME'].includes(node.tagName)) return;

            const compStyle = window.getComputedStyle(node);
            
            // Если элемент фиксированный и прижат к низу экрана
            if ((compStyle.position === 'fixed' || compStyle.position === 'sticky') && compStyle.bottom === '0px') {
                if (!node.dataset.insetsAdjusted) {
                    // Используем transform, так как margin/padding могут сломать верстку внутри самого баннера
                    node.style.setProperty('transform', `translateY(-${'$'}{bottomInset}px)`, 'important');
                    node.dataset.insetsAdjusted = 'true';
                }
            }
        }

        // 3. Обрабатываем элементы, которые уже есть в DOM 
        // (обычно попапы лежат прямо в корне body)
        Array.from(document.body.children).forEach(shiftFixedElement);

        // 4. Следим за новыми элементами, которые добавляются динамически (как куки-баннеры)
        const observer = new MutationObserver((mutations) => {
            mutations.forEach((mutation) => {
                mutation.addedNodes.forEach(shiftFixedElement);
            });
        });

        // Отслеживаем только прямых потомков body для высокой производительности
        observer.observe(document.body, { childList: true });
    })();
    """.trimIndent()

    evaluateJavascript(js, null)
}

fun WebView.setInsetsListener(insetsListener: (WindowInsetsCompat) -> Unit) {
    ViewCompat.setOnApplyWindowInsetsListener(this) { webView, insets ->
        insetsListener.invoke(insets)
        (webView as? WebView)?.injectInsets(insets)
        insets
    }
}

fun SwipeRefreshLayout.applyStatusBarInset() {
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, windowInsets ->
        val l = (view as? SwipeRefreshLayout) ?: return@setOnApplyWindowInsetsListener windowInsets

        val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())

        val density = view.resources.displayMetrics.density
        val startOffset = insets.top
        val endOffset = startOffset + (64 * density).toInt()
        l.setProgressViewOffset(false, startOffset, endOffset)

        windowInsets
    }
}

private class BottomNavInsetState(
    val initialMarginBottom: Int,
    val layoutListener: ViewTreeObserver.OnGlobalLayoutListener?,
    val attachListener: View.OnAttachStateChangeListener?
)

fun View.applyBottomNavInsetsToMargin() {
    if (getTag(R.id.bottom_nav_inset_tag) != null) return

    val initialMarginBottom = marginBottom

    ViewCompat.setOnApplyWindowInsetsListener(this) { view, windowInsets ->
        val types = WindowInsetsCompat.Type.navigationBars()
        val bottomInset = windowInsets.getInsets(types).bottom
        val bottomNavHeight = (view.context as? BottomNavProvider)?.getBottomNavHeight() ?: 0
        val extraHeight = maxOf(bottomNavHeight, bottomInset)

        val targetMargin = initialMarginBottom + extraHeight
        (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let { layoutParams ->
            if (layoutParams.bottomMargin != targetMargin) {
                layoutParams.updateMargins(bottom = targetMargin)
                view.layoutParams = layoutParams
            }
        } ?: Timber.d("debug_dmm $view layout params is not instance of ViewGroup.MarginLayoutParams")

        windowInsets
    }

    var layoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    var attachListener: View.OnAttachStateChangeListener? = null

    (context as? BottomNavProvider)?.let { provider ->
        layoutListener = object : ViewTreeObserver.OnGlobalLayoutListener {
            private var lastHeight = -1
            override fun onGlobalLayout() {
                val currentHeight = provider.getBottomNavHeight()
                if (currentHeight != lastHeight) {
                    lastHeight = currentHeight
                    ViewCompat.requestApplyInsets(this@applyBottomNavInsetsToMargin)
                }
            }
        }

        attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                layoutListener?.let { v.viewTreeObserver.addOnGlobalLayoutListener(it) }
                ViewCompat.requestApplyInsets(v)
            }

            override fun onViewDetachedFromWindow(v: View) {
                layoutListener?.let { v.viewTreeObserver.removeOnGlobalLayoutListener(it) }
            }
        }

        if (isAttachedToWindow) {
            viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
        }
        addOnAttachStateChangeListener(attachListener)
    }

    setTag(
        R.id.bottom_nav_inset_tag,
        BottomNavInsetState(
            initialMarginBottom = initialMarginBottom,
            layoutListener = layoutListener,
            attachListener = attachListener
        )
    )

    ViewCompat.requestApplyInsets(this)
}

fun View.removeBottomNavInsetsFromMargin(resetMarginToInitial: Boolean = true) {
    val state = getTag(R.id.bottom_nav_inset_tag) as? BottomNavInsetState ?: return

    ViewCompat.setOnApplyWindowInsetsListener(this, null)

    state.attachListener?.let { removeOnAttachStateChangeListener(it) }
    state.layoutListener?.let {
        if (viewTreeObserver.isAlive) {
            viewTreeObserver.removeOnGlobalLayoutListener(it)
        }
    }

    if (resetMarginToInitial) {
        (layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
            if (params.bottomMargin != state.initialMarginBottom) {
                params.updateMargins(bottom = state.initialMarginBottom)
                layoutParams = params
            }
        }
    }

    setTag(R.id.bottom_nav_inset_tag, null)

    ViewCompat.requestApplyInsets(this)
}

fun View.applyBottomNavInsetsToPadding() {
    if (getTag(R.id.bottom_nav_inset_tag) == true) return
    setTag(R.id.bottom_nav_inset_tag, true)

    val initialPaddingBottom = paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, windowInsets ->
        val types = WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()
        val bottomInset = windowInsets.getInsets(types).bottom
        val bottomNavHeight = (view.context as? BottomNavProvider)?.getBottomNavHeight() ?: 0
        val extraHeight = maxOf(bottomNavHeight, bottomInset)

        val targetPadding = initialPaddingBottom + extraHeight
        if (view.paddingBottom != targetPadding) {
            view.updatePadding(bottom = targetPadding)
        }

        windowInsets
    }

    (context as? BottomNavProvider)?.let { provider ->
        val layoutListener = object : ViewTreeObserver.OnGlobalLayoutListener {
            private var lastHeight = -1
            override fun onGlobalLayout() {
                val currentHeight = provider.getBottomNavHeight()
                if (currentHeight > 0 && currentHeight != lastHeight) {
                    lastHeight = currentHeight
                    ViewCompat.requestApplyInsets(this@applyBottomNavInsetsToPadding)
                }
            }
        }
        if (isAttachedToWindow) viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = v.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
            override fun onViewDetachedFromWindow(v: View) = v.viewTreeObserver.removeOnGlobalLayoutListener(layoutListener)
        })
    }
}

@Composable
fun rememberBottomNavInsets(): Dp {
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current

    val systemBottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    var customNavHeightDp by remember { mutableStateOf(0.dp) }

    DisposableEffect(context, view, density) {
        val provider = context as? BottomNavProvider

        val updateHeight = {
            val heightPx = provider?.getBottomNavHeight() ?: 0
            val heightDp = with(density) { heightPx.toDp() }
            if (customNavHeightDp != heightDp) {
                customNavHeightDp = heightDp
            }
        }

        updateHeight()

        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            updateHeight()
        }
        view.viewTreeObserver.addOnGlobalLayoutListener(listener)

        onDispose {
            view.viewTreeObserver.removeOnGlobalLayoutListener(listener)
        }
    }

    return if (customNavHeightDp > 0.dp) customNavHeightDp else systemBottomInset
}

fun String.toRegexOrNull() = takeIf { it.isNotBlank() }?.toRegex()

fun String.takeIfNotBlank() = takeIf { it.isNotBlank() }

fun Group.setContentEnabled(enabled: Boolean) {
    val referencedIds = this.referencedIds
    val parentView = this.parent as? View ?: return

    for (id in referencedIds) {
        parentView.findViewById<View>(id)?.isEnabled = enabled
    }
}

inline fun <reified T : Fragment> NavController.attachDestinationToGraph(
    @IdRes destId: Int,
    @IdRes graphId: Int
) {
    val targetGraph = graph.findNode(graphId) as? NavGraph
        ?: error("The nested graph with the id: $graphId was not found in the root graph")

    if (targetGraph.findNode(destId) == null) {
        val navigator = navigatorProvider.getNavigator(FragmentNavigator::class.java)

        val destination = navigator.createDestination().apply {
            id = destId
            setClassName(T::class.java.name)
            label = T::class.java.simpleName
        }

        targetGraph.addDestination(destination)
    }
}

fun countryCodeToFlag(countryCode: String): String {
    return countryCode
        .uppercase()
        .map { char ->
            String(Character.toChars(char.code + 0x1F1E6 - 'A'.code))
        }
        .joinToString("")
}
