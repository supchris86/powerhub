package com.williamsfyi.powerhub

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.util.Calendar

object Alerts {
    const val CH_SAFETY = "safety"
    const val CH_BATTERY = "battery"
    const val CH_LINK = "link"
    private const val ID_SAFETY = 10
    private const val ID_BATTERY = 11
    private const val ID_REMIND = 12

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannels(listOf(
            NotificationChannel(CH_SAFETY, "Safety warnings", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Reversed clamps, short circuits, overheating and low voltage while jumping"
            },
            NotificationChannel(CH_BATTERY, "Battery and recharge reminders", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(CH_LINK, "Watch link", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Keeps PowerHub ready for your Pebble. You can hide this one."
                setShowBadge(false)
            },
        ))
    }

    fun open(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun post(ctx: Context, id: Int, channel: String, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val n = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_bolt)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open(ctx))
            .setAutoCancel(true)
            .setPriority(if (channel == CH_SAFETY) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .build()
        @Suppress("MissingPermission")
        NotificationManagerCompat.from(ctx).notify(id, n)
    }

    fun safety(ctx: Context, r: Reading) = post(ctx, ID_SAFETY, CH_SAFETY, r.clamps.title, r.clamps.advice)

    fun clearSafety(ctx: Context) = NotificationManagerCompat.from(ctx).cancel(ID_SAFETY)

    /** Like the original app: quiet outside 10 am – 8 pm. */
    private fun daytime(): Boolean = Calendar.getInstance().get(Calendar.HOUR_OF_DAY) in 10 until 20

    /**
     * Tells the user once each time the battery crosses into a new band: below 60 %, below 30 %,
     * and back to full. Called with every new battery reading.
     */
    fun battery(ctx: Context, battery: Int) {
        val store = Store.get(ctx)
        val name = store.starter.value?.name ?: "Your jump starter"
        val band = when {
            battery >= 100 -> 100
            battery < 30 -> 30
            battery < 60 -> 60
            else -> store.alertBand.takeIf { it == 100 || it == 60 } ?: 60
        }
        val previous = store.alertBand
        if (band == previous) return
        store.alertBand = band
        if (!store.settings.value.batteryAlerts || !daytime()) return
        when {
            band == 100 && previous != 100 -> post(ctx, ID_BATTERY, CH_BATTERY, "$name is fully charged", "Unplug it and keep it in the car.")
            band == 30 -> post(ctx, ID_BATTERY, CH_BATTERY, "$name is at $battery%", "Recharge it soon so it's ready when you need it.")
            band == 60 && previous == 100 -> post(ctx, ID_BATTERY, CH_BATTERY, "$name is at $battery%", "Top it up when you get a chance.")
        }
    }

    /** "Recharge every few months" reminder, from when it was last seen full. */
    fun maybeRemind(ctx: Context) {
        val store = Store.get(ctx)
        val months = store.settings.value.reminderMonths
        if (months <= 0 || store.starter.value == null || !daytime()) return
        val since = maxOf(store.fullAt, store.remindedAt)
        if (since == 0L) { store.remindedAt = System.currentTimeMillis(); return }
        if (System.currentTimeMillis() - since < months * 30L * 24 * 3600 * 1000) return
        store.remindedAt = System.currentTimeMillis()
        post(ctx, ID_REMIND, CH_BATTERY, "Time to recharge your jump starter",
            "It's been $months months since it was last full. Lithium jump starters slowly drain, so give it a full charge.")
    }
}
