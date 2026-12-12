package com.shadow.app.life

import android.os.Bundle
import com.shadow.app.Destination
import com.shadow.app.ScreenState
import com.shadow.bot.MessageRef
import com.shadow.bot.ResourceRef

/** Navigation identifiers only. The result never stores readable record data or account credentials. */
internal data class LifeReturn(
    val gateway: String?, val entry: String?, val from: Destination, val back: Destination,
    val query: String?, val anchor: MessageRef?, val returned: Boolean = false, val card: ResourceRef? = null, val project: String? = null, val projectScope: String? = null
) {
    val requiresEntry get() = from.hasChatOrigin()

    fun accepts(state: ScreenState, destination: Destination): Boolean =
        state.destination == destination && (entry == null || state.bot.selected == entry)

    fun bundle() = Bundle().apply {
        putString("gateway", gateway); putString("entry", entry)
        putBundle("from", from.encodeRoute()); putBundle("back", back.encodeRoute())
        putString("query", query); putString("anchorId", anchor?.id); putString("anchorRole", anchor?.role)
        putString("project", project); putString("projectScope", projectScope)
        putBoolean("returned", returned); putBundle("card", card?.encodeRef())
    }
    companion object {
        fun launch(state: ScreenState, gateway: String?, direct: Boolean): LifeReturn {
            val from = state.destination
            val origin = (from as? Destination.Resource)?.origin ?: from
            val thread = from.hasChatOrigin()
            return LifeReturn(gateway, state.bot.selected.takeIf { thread }, from, if (direct) origin else from,
                state.bot.searchQuery.takeIf { origin in setOf(Destination.Search, Destination.MessageContext) },
                state.bot.messageContext?.anchor.takeIf { origin == Destination.MessageContext })
        }
        fun read(input: Bundle?): LifeReturn? = runCatching {
            val data = requireNotNull(input)
            val anchor = data.getString("anchorId")?.let { MessageRef(it, requireNotNull(data.getString("anchorRole"))) }
            LifeReturn(data.getString("gateway"), data.getString("entry"), requireNotNull(data.getBundle("from")).route(),
                requireNotNull(data.getBundle("back")).route(), data.getString("query"), anchor, data.getBoolean("returned"),
                data.getBundle("card")?.ref(),data.getString("project"),data.getString("projectScope"))
        }.getOrNull()
    }
}

private fun Destination.hasChatOrigin(): Boolean = when (this) {
    Destination.Chat, Destination.Search, Destination.MessageContext, Destination.ResourcePicker -> true
    is Destination.Project -> picking
    is Destination.Resource -> origin.hasChatOrigin()
    else -> false
}

private fun ResourceRef.encodeRef() = Bundle().apply { putString("kind", kind); putString("id", id); putString("scope", lifeSourceScope); putString("parent", parentId) }
private fun Bundle.ref() = ResourceRef(requireNotNull(getString("kind")), requireNotNull(getString("id")), getString("scope"), getString("parent"))
private fun Destination.encodeRoute(): Bundle = Bundle().also { out ->
    val name = when (this) {
        is Destination.Module -> { out.putString("module", module.name); out.putBoolean("fromSearch", fromSearch); "module" }
        Destination.Profile -> "profile"
        Destination.OverviewSearch -> "overview-search"
        Destination.Chat -> "chat"
        Destination.Search -> "search"
        Destination.MessageContext -> "context"
        Destination.ResourcePicker -> "picker"
        is Destination.Project -> { out.putString("id", id); out.putBoolean("picking", picking); out.putBundle("origin", origin.encodeRoute()); "project" }
        is Destination.Resource -> { out.putBundle("ref", ref.encodeRef()); out.putBundle("origin", origin.encodeRoute()); "resource" }
        else -> "ecosystem"
    }
    out.putString("name", name)
}

private fun Bundle.route(): Destination = when (getString("name")) {
    "chat" -> Destination.Chat
    "search" -> Destination.Search
    "context" -> Destination.MessageContext
    "picker" -> Destination.ResourcePicker
    "project" -> Destination.Project(requireNotNull(getString("id")), getBoolean("picking"), getBundle("origin")?.route() ?: Destination.Ecosystem)
    "resource" -> Destination.Resource(requireNotNull(getBundle("ref")).ref(), requireNotNull(getBundle("origin")).route())
    "module" -> Destination.Module(com.shadow.app.ShadowModule.valueOf(requireNotNull(getString("module"))), getBoolean("fromSearch"))
    "profile" -> Destination.Profile
    "overview-search" -> Destination.OverviewSearch
    "ecosystem" -> Destination.Ecosystem
    else -> error("无法恢复原入口。")
}
