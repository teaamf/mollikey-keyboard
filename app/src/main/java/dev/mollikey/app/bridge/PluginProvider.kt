package dev.mollikey.app.bridge

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.SystemClock
import dev.mollikey.app.VariantBridge
import dev.mollikey.core.bridge.*
import dev.mollikey.core.model.TextSanitizer

/**
 * D56: suggestions from another installed app (a plugin, PluginProtocol). Never chosen by default; the Phone services
 * page names the app and says the text leaves MolliKey and what may happen to it. Bound only while asked and while
 * the keyboard is on screen (closed when it hides, D51). A plugin that stops answering is tried once more, then left
 * until something changes. Main thread only.
 */
class PluginProvider(
    private val context: Context,
    private val component: ComponentName,
    label: String,
    capabilities: Set<Capability>,
    network: Disclosure,
    private val expectedUid: Int? = null,
) : SuggestionProvider, AutoCloseable {
    override val info = ProviderInfo(idOf(component), label, capabilities, ImplementationKind.INSTALLED,
        DataUse("the app “$label”", buildSet { add(ContextNeed.CURRENT_WORD); if (Capability.NEXT_WORD in capabilities) add(ContextNeed.PREVIOUS_WORD) },
            leavesMolliKey = true, network = network, keeps = Disclosure.UP_TO_PROVIDER))

    private var remote: Messenger? = null
    private var bound = false
    private var queued: (() -> Unit)? = null
    private var seq = 0
    private class Pending(
        val seq: Int,
        val request: SuggestionRequest,
        val reply: (List<Suggestion>) -> Unit,
        val token: Any = Any(),
    )
    private var pending: Pending? = null
    private var activeReplyToken: Any? = null
    private val stall = StallGuard(STALL_MS)

    private val isSamePackageDebug: Boolean
        get() {
            val flags = runCatching { context.applicationInfo?.flags ?: 0 }.getOrDefault(0)
            val debuggable = (flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            return debuggable && component.packageName == context.packageName
        }

    private fun resolveExpectedUid(): Int? = expectedUid ?: runCatching {
        context.packageManager.getServiceInfo(component, 0).applicationInfo?.uid
    }.getOrNull()

    private fun isExpectedReplySender(sendingUid: Int): Boolean =
        isValidReplySender(sendingUid, resolveExpectedUid(), Process.myUid(), isSamePackageDebug)

    private fun clearPending() {
        pending = null
        activeReplyToken = null
    }

    init {
        if (VariantBridge.ACTIVE) VariantBridge.attachPluginProvider(this, { activeReplyToken }, { stall.givenUp })
    }

    internal fun handleReply(myToken: Any, m: Message): Boolean {
        if (m.what != PluginProtocol.MSG_SUGGESTIONS) return true
        if (activeReplyToken !== myToken) return true
        if (!isExpectedReplySender(m.sendingUid)) return true
        val p = pending?.takeIf { it.seq == m.arg1 && it.token === myToken } ?: return true
        clearPending()
        stall.answered()
        val suggestions = runCatching {
            val bundle = m.peekData()?.apply { classLoader = null }
            PluginProtocol.answer(
                p.request,
                bundle?.getStringArrayList(PluginProtocol.KEY_TEXTS),
                bundle?.getStringArrayList(PluginProtocol.KEY_KINDS),
            )
        }.getOrDefault(emptyList())
        p.reply(suggestions)
        return true
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) { remote = Messenger(service); queued?.invoke(); queued = null }
        override fun onServiceDisconnected(name: ComponentName) { remote = null }
        override fun onBindingDied(name: ComponentName) { closeBinding() }
        override fun onNullBinding(name: ComponentName) { closeBinding() }
    }

    override fun availability(): Availability = when {
        runCatching { context.packageManager.getServiceInfo(component, 0) }.isFailure -> Availability.Unavailable("The app is no longer installed")
        stall.givenUp -> Availability.Unavailable("The app stopped answering. It is tried again when the keyboard next opens.")
        else -> Availability.Available
    }

    override fun suggest(request: SuggestionRequest, reply: (List<Suggestion>) -> Unit) {
        when (stall.beforeRequest(SystemClock.uptimeMillis())) {
            StallGuard.Action.GO -> {}
            StallGuard.Action.RESTART -> closeBinding()
            StallGuard.Action.GIVE_UP -> { clearPending(); closeBinding(); return reply(emptyList()) }
        }
        val mine = Pending(++seq, request, reply)
        pending = mine
        activeReplyToken = mine.token
        val replyMessenger = Messenger(Handler(Looper.getMainLooper()) { m -> handleReply(mine.token, m) })
        val send = {
            val msg = Message.obtain(null, PluginProtocol.MSG_SUGGEST).apply {
                arg1 = mine.seq
                replyTo = replyMessenger
                data = Bundle().apply {
                    putString(PluginProtocol.KEY_WORD, request.currentWord)
                    request.previousWord?.let { putString(PluginProtocol.KEY_PREVIOUS, it) }
                    request.languageTag?.let { putString(PluginProtocol.KEY_LANGUAGE, it) }
                    putInt(PluginProtocol.KEY_MAX, request.maxResults)
                    putStringArrayList(PluginProtocol.KEY_WANTED, ArrayList(request.wanted.map { it.name }))
                }
            }
            stall.sent(SystemClock.uptimeMillis())
            if (runCatching { remote?.send(msg) }.isFailure) {
                stall.withdrawn()
                clearPending()
                closeBinding()
                reply(emptyList())
            }
        }
        if (remote != null) send() else { queued = send; bind() }
    }

    private fun bind() {
        if (bound) return
        bound = runCatching { context.bindService(Intent(PluginProtocol.ACTION).setComponent(component), connection, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (!bound) {
            queued = null
            val current = pending
            clearPending()
            current?.reply?.invoke(emptyList())
        }
    }

    private fun closeBinding() {
        if (bound) runCatching { context.unbindService(connection) }
        bound = false; remote = null; queued = null
    }

    val isOpen get() = bound

    /** Withdraw an unsent request as well as its reply; an IPC message already sent cannot be recalled. */
    override fun cancel() { queued = null; clearPending(); stall.withdrawn() }

    /** The keyboard went away: let go of the app; a given-up plugin is tried afresh next time. */
    override fun close() { clearPending(); stall.reset(); closeBinding() }

    companion object {
        private const val STALL_MS = 3000L
        fun idOf(c: ComponentName) = "plugin:" + c.flattenToShortString()

        internal fun isValidReplySender(
            sendingUid: Int,
            expectedUid: Int?,
            myUid: Int,
            samePackageDebug: Boolean,
        ): Boolean {
            if (samePackageDebug) {
                return sendingUid == -1 || sendingUid == myUid
            }
            val uid = expectedUid ?: return false
            return sendingUid >= 0 && sendingUid == uid
        }

        internal fun isEligibleService(
            servicePackage: String,
            hostPackage: String,
            debuggable: Boolean,
            exported: Boolean,
            flags: Int,
            permission: String?,
            hasPermission: (String) -> Boolean,
        ): Boolean {
            val samePackage = servicePackage == hostPackage
            if (samePackage && !debuggable) return false
            if ((flags and ServiceInfo.FLAG_ISOLATED_PROCESS) != 0) return false
            if (samePackage && debuggable) return true
            if (!exported) return false
            if (!permission.isNullOrEmpty() && !hasPermission(permission)) return false
            return true
        }

        /** Every installed plugin (PluginProtocol): another app's exported service answering MolliKey's action. */
        fun discover(context: Context): List<PluginProvider> {
            val pm = context.packageManager
            val debuggable = (runCatching { context.applicationInfo?.flags ?: 0 }.getOrDefault(0) and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            val found = runCatching { pm.queryIntentServices(Intent(PluginProtocol.ACTION), PackageManager.GET_META_DATA) }.getOrDefault(emptyList())
            return found.mapNotNull { r ->
                val s = r.serviceInfo ?: return@mapNotNull null
                if (!isEligibleService(
                        servicePackage = s.packageName,
                        hostPackage = context.packageName,
                        debuggable = debuggable,
                        exported = s.exported,
                        flags = s.flags,
                        permission = s.permission,
                        hasPermission = { perm -> context.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED },
                    )
                ) return@mapNotNull null
                val caps = PluginProtocol.capabilities(s.metaData?.getString(PluginProtocol.META_CAPABILITIES)).ifEmpty { return@mapNotNull null }
                // "yes" is believed; "no" can't be checked from here, so it stays the app's word ("up to that app").
                val net = if (s.metaData?.getString(PluginProtocol.META_NETWORK)?.lowercase() == "yes") Disclosure.YES else Disclosure.UP_TO_PROVIDER
                val label = TextSanitizer.stripControlAndBidi(runCatching { s.loadLabel(pm).toString() }.getOrDefault("")).ifBlank { s.packageName }
                PluginProvider(
                    context = context,
                    component = ComponentName(s.packageName, s.name),
                    label = label,
                    capabilities = caps,
                    network = net,
                    expectedUid = s.applicationInfo?.uid,
                )
            }
        }
    }
}
