package com.github.libretube.ui.extensions

import android.widget.TextView
import androidx.core.view.isVisible
import com.github.libretube.R
import com.github.libretube.api.SubscriptionHelper
import com.github.libretube.constants.PreferenceKeys
import com.github.libretube.helpers.PreferenceHelper
import com.github.libretube.util.CrashManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun TextView.setupSubscriptionButton(
    channelId: String?,
    channelName: String,
    channelAvatar: String?,
    channelVerified: Boolean,
    notificationBell: MaterialButton? = null,
    isSubscribed: Boolean? = null,
    onIsSubscribedChange: (Boolean) -> Unit = {}
) {
    if (channelId == null) return

    val notificationsEnabled = PreferenceHelper
        .getBoolean(PreferenceKeys.NOTIFICATION_ENABLED, true)
    var subscribed = false

    fun updateUIStateAndNotifyObservers() {
        onIsSubscribedChange(subscribed)

        this@setupSubscriptionButton.text =
            if (subscribed) context.getString(R.string.unsubscribe)
            else context.getString(R.string.subscribe)

        notificationBell?.isVisible = subscribed && notificationsEnabled
        this@setupSubscriptionButton.isVisible = true
    }

    CoroutineScope(Dispatchers.IO).launch {
        try {
            subscribed = isSubscribed ?: SubscriptionHelper.isSubscribed(channelId) ?: false

            withContext(Dispatchers.Main) {
                updateUIStateAndNotifyObservers()
            }
        } catch (e: Throwable) {
            CrashManager.report("ERROR_SUSCRIPCION", e)
        }
    }

    notificationBell?.setupNotificationBell(channelId)

    val setSubscriptionState: (Boolean) -> Unit = { subscribe ->
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (subscribe) {
                    SubscriptionHelper.subscribe(
                        channelId,
                        channelName,
                        channelAvatar,
                        channelVerified
                    )
                } else {
                    SubscriptionHelper.unsubscribe(channelId)
                }
            } catch (e: Throwable) {
                CrashManager.report("ERROR_SUSCRIPCION", e)
            }
        }
        subscribed = subscribe
        // También lo llama "Deshacer" de la Snackbar, fuera del try del clic.
        try {
            updateUIStateAndNotifyObservers()
        } catch (e: Throwable) {
            CrashManager.report("ERROR_SUSCRIPCION", e)
        }
    }

    setOnClickListener {
        CoroutineScope(Dispatchers.Main).launch {
            try {
                val willSubscribe = !subscribed

                if (!willSubscribe) {
                    Snackbar
                        .make(
                            rootView,
                            context.getString(R.string.unsubscribe_snackbar_message, channelName),
                            Snackbar.LENGTH_SHORT
                        )
                        .setAction(R.string.undo) {
                            setSubscriptionState(true)
                        }.show()
                }

                setSubscriptionState(willSubscribe)
            } catch (e: Throwable) {
                // Un fallo al suscribirse no debe cerrar la app: se avisa al panel con el detalle.
                CrashManager.report("ERROR_SUSCRIPCION", e)
            }
        }
    }
}