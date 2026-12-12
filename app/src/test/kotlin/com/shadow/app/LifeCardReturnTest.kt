package com.shadow.app

import android.app.Application
import android.app.Activity
import androidx.lifecycle.ViewModelProvider
import org.robolectric.Robolectric
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import com.shadow.app.life.LifeReturn
import com.shadow.app.life.LifeShellDestination
import com.shadow.app.life.LifeWorkspaceActivity
import com.shadow.bot.BotState
import com.shadow.bot.MessageContextPage
import com.shadow.bot.MessageRef
import com.shadow.bot.ResourceRef
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LifeCardReturnTest {
    private val card = ResourceRef("life.weightTrend", "30d", "a".repeat(64))
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun lifeRoundTripRetainsTheModuleSearchBackRoute() {
        val module = Destination.Module(ShadowModule.Money, fromSearch = true)
        val ticket = LifeReturn.launch(ScreenState(destination = module), null, direct = false)
        assertEquals(module, LifeReturn.read(ticket.bundle())?.back)
    }

    @Test fun directCardRetainsItsContactAndSearchAnchorAcrossSavedState() {
        val anchor = MessageRef("message_one", "user")
        val bot = BotState(selected = "a", searchQuery = "午餐", messageContext = MessageContextPage("host", "a", 1, anchor, emptyList(), null, null))
        val route = Destination.Resource(card, Destination.MessageContext)
        val opened = ScreenState(bot = bot, destination = route)
        val ticket = LifeReturn.launch(opened, "gateway_1", direct = true).copy(returned = true, card = card)
        val restored = requireNotNull(LifeReturn.read(ticket.bundle()))
        assertEquals(ticket, restored)
        assertEquals(Destination.MessageContext, restored.back)
        assertEquals("午餐", restored.query)
        assertEquals(anchor, restored.anchor)
        assertTrue(restored.accepts(opened, route))
        assertFalse(restored.accepts(opened.copy(bot = bot.copy(selected = "b")), route))
        val chat = ScreenState(bot = bot, destination = Destination.Chat)
        val chatTicket = LifeReturn.launch(chat, "gateway_1", direct = true)
        assertFalse(chatTicket.accepts(chat.copy(bot = bot.copy(selected = "b")), Destination.Chat))
        assertTrue(chatTicket.requiresEntry)
    }

    @Test fun aNewViewModelConsumesTheChildResultEvenThoughTheOriginalProjectPageWasNotComposed() {
        val firstHandle = SavedStateHandle()
        val original = BotViewModel(app, firstHandle)
        val project = Destination.Project("life")
        original.navigate(project)
        assertTrue(original.beginLife(false))
        val copy = SavedStateHandle(firstHandle.keys().associateWith { firstHandle.get<Bundle>(it) })
        val restored = BotViewModel(app, copy)
        assertEquals(Destination.Ecosystem, restored.state.value.destination)
        restored.finishLife(false, null)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(project, restored.state.value.destination)
        assertTrue(copy.keys().isEmpty())
        assertTrue(restored.beginLife(false))
    }

    @Test fun theHostResultRegistryDeliversToAFreshActivityWithoutReopeningTheResourceScreen() {
        val original = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = original.get()
        val vm = ViewModelProvider(activity)[BotViewModel::class.java]
        val project = Destination.Project("life")
        vm.navigate(project)
        activity.openLife(Intent(activity, LifeWorkspaceActivity::class.java), direct = false)
        val request = requireNotNull(shadowOf(activity).nextStartedActivityForResult)
        val saved = Bundle()
        original.pause().saveInstanceState(saved).stop().destroy()
        val next = Robolectric.buildActivity(MainActivity::class.java).create(saved).start().resume()
        try {
            val fresh = ViewModelProvider(next.get())[BotViewModel::class.java]
            assertNotSame(vm, fresh)
            assertEquals(Destination.Ecosystem, fresh.state.value.destination)
            assertTrue(next.get().activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_CANCELED, null))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(project, fresh.state.value.destination)
        } finally { next.pause().stop().destroy() }
    }

    @Test fun aReturnedCardForAnotherGatewayCannotChangeAnyDraft() {
        val vm = BotViewModel(app, SavedStateHandle())
        vm.navigate(Destination.Project("life"))
        assertTrue(vm.beginLife(false))
        vm.finishLife(true, Intent().putExtra(LifeWorkspaceActivity.GATEWAY_SESSION, "different")
            .putExtra(LifeWorkspaceActivity.CARD_KIND, card.kind).putExtra(LifeWorkspaceActivity.CARD_ID, card.id)
            .putExtra(LifeWorkspaceActivity.CARD_SCOPE, card.lifeSourceScope))
        assertTrue(vm.state.value.resourceDrafts.isEmpty())
        assertNotNull(vm.state.value.notice)
        assertTrue(vm.beginLife(false))
    }

    @Test fun theHostSwitchesToOverviewAndCanOpenLifeAgain() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        try {
            val activity = controller.get()
            val vm = ViewModelProvider(activity)[BotViewModel::class.java]
            vm.navigate(Destination.Project("life"))
            activity.openLife(Intent(activity, LifeWorkspaceActivity::class.java), direct = false)
            val request = requireNotNull(shadowOf(activity).nextStartedActivityForResult)
            assertTrue(activity.activityResultRegistry.dispatchResult(request.requestCode, LifeShellDestination.Overview.resultCode, null))
            assertEquals(Destination.Ecosystem, vm.state.value.destination)
            assertTrue(vm.beginLife(false))
        } finally { controller.pause().stop().destroy() }
    }
}
