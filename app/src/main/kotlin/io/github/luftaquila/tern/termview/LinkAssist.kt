// Copyright (C) 2026 luftaquila
// SPDX-License-Identifier: GPL-3.0-only
// Additional terms under GPL section 7 apply; see NOTICE.

package io.github.luftaquila.tern.termview

import android.app.ActivityOptions
import android.app.PendingIntent
import android.app.RemoteAction
import android.content.Context
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.LocaleList
import android.os.Looper
import android.view.textclassifier.TextClassification
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextClassifier
import kotlin.concurrent.thread

/**
 * The action Android offers for a web address, as in the selection toolbar of a text field: its
 * name, its icon and what it starts. It comes from the device's text classifier, which is given
 * the address and nothing else. All of it is used from the main thread.
 */
internal class LinkAssist(private val context: Context) {
    /** [action] with its [icon] loaded; null when the action is to be shown without one. */
    class Offer(val action: RemoteAction, val icon: Drawable?)

    private val main = Handler(Looper.getMainLooper())

    /** The address last asked about, whether the classifier has answered, and what it offered. */
    private var url: String? = null
    private var known = false
    private var offer: Offer? = null
    private var answered: (() -> Unit)? = null

    /** What the classifier offers for [url]; null when nothing, or when it has not answered yet. */
    fun offerFor(url: String): Offer? = if (url == this.url) offer else null

    /**
     * Asks the classifier about [url] unless it is the address last asked about. Returns whether
     * the answer is known now; if not, [answered] runs once it is.
     */
    fun request(url: String, answered: () -> Unit): Boolean {
        if (url == this.url) {
            if (!known) this.answered = answered
            return known
        }
        this.url = url
        offer = null
        this.answered = null
        val classifier = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            context.getSystemService(TextClassificationManager::class.java)?.textClassifier
        } else {
            // Earlier versions have no list of actions to take the offer from.
            null
        }
        known = classifier == null
        if (classifier == null) return true
        val locales = context.resources.configuration.locales
        this.answered = answered
        // The classifier may not be called on the main thread.
        thread(name = "link-assist", isDaemon = true) {
            val action = try {
                classify(classifier, url, locales)
            } catch (e: RuntimeException) {
                null
            }
            main.post { answer(url, action) }
        }
        return false
    }

    private fun answer(url: String, action: RemoteAction?) {
        if (url != this.url || known) return
        known = true
        offer = action?.let { Offer(it, if (it.shouldShowIcon()) it.icon.loadDrawable(context) else null) }
        val callback = answered
        answered = null
        callback?.invoke()
    }

    private fun classify(classifier: TextClassifier, url: String, locales: LocaleList): RemoteAction? {
        val request = TextClassification.Request.Builder(url, 0, url.length).setDefaultLocales(locales).build()
        val result = classifier.classifyText(request)
        // Only what it offers for a web address: it may take the text for something else.
        if (result.entityCount == 0 || result.getEntity(0) != TextClassifier.TYPE_URL) return null
        return result.actions.firstOrNull()
    }

    /** Starts [offer] the way a text field does. False when it can no longer be started. */
    fun start(offer: Offer): Boolean = try {
        val intent = offer.action.actionIntent
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // The activity is started on behalf of this app, which is on the screen.
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
            } else {
                @Suppress("DEPRECATION")
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            }
            intent.send(ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(mode).toBundle())
        } else {
            intent.send()
        }
        true
    } catch (e: PendingIntent.CanceledException) {
        false
    }
}
