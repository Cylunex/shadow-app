package com.shadow.app.life

import android.app.Application
import com.shadow.app.workspaceIntent
import com.shadow.bot.ResourceRef
import com.shadow.bot.ResourcePage
import com.shadow.bot.ResourceField
import org.robolectric.RuntimeEnvironment
import com.shadow.life.ProductSession
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LifeCardSourceTest {
    @Test fun matchesTheLifeServerAcrossAndroidSessionsButDistinguishesDataOwners() {
        val owner = ProductSession("android-local-id", "subject_fixture", "https://life.example.com", "{}",
            issuer = "https://id.example.com/oidc", environmentId = "journal-fixture")
        assertEquals("46482f2e5c3c8378c06838c8c375ee17c4e52c9b17e92129949bcbeefc61c995", owner.cardScope())
        assertEquals(owner.cardScope(), owner.copy(oidcSub = "different-login", generation = 15).cardScope())
        assertNotEquals(owner.cardScope(), owner.copy(subjectId = "another_subject").cardScope())
        assertNotEquals(owner.cardScope(), owner.copy(environmentId = "another-zone").cardScope())
        assertNull(owner.copy(issuer = "").cardScope())
    }

    @Test fun chatMealOpensTheOriginalDateAndRecordWithTheVerifiedBusinessOwner() {
        val owner = ProductSession("android-local-id", "subject_fixture", "https://life.example.com", "{}",
            issuer = "https://id.example.com/oidc", environmentId = "journal-fixture")
        val ref = ResourceRef("life.meal", "meal_fixture", owner.cardScope())
        val page = ResourcePage(ref, "午餐", "", listOf(ResourceField("日期", "2026-04-13")))
        val context = RuntimeEnvironment.getApplication()
        val intent = page.workspaceIntent(context, owner)
        assertEquals(LifeWorkspaceActivity::class.java.name, intent.component?.className)
        assertEquals("2026-04-13", intent.getStringExtra(LifeWorkspaceActivity.DATE))
        assertEquals(ref.id, intent.getStringExtra("com.shadow.app.life.MEAL"))
        assertEquals(owner.subjectId, intent.getStringExtra("com.shadow.app.life.SUBJECT"))
        assertThrows(IllegalArgumentException::class.java) { page.workspaceIntent(context, owner.copy(subjectId = "other_subject")) }
        assertThrows(NoSuchElementException::class.java) { page.copy(fields = emptyList()).workspaceIntent(context, owner) }
        val rolling=page.copy(ref=ResourceRef.weightTrend.copy(lifeSourceScope=owner.cardScope())).workspaceIntent(context,owner)
        assertEquals("Weight",rolling.getStringExtra(LifeWorkspaceActivity.PAGE))
        assertFalse(rolling.hasExtra(LifeWorkspaceActivity.DATE))
        val dated=ResourceRef.weightTrendEnding(java.time.LocalDate.parse("2024-02-29")).copy(lifeSourceScope=owner.cardScope())
        val frozen=page.copy(ref=dated,fields=emptyList()).workspaceIntent(context,owner)
        assertEquals("2024-02-29",frozen.getStringExtra(LifeWorkspaceActivity.DATE))
        assertEquals(owner.subjectId,frozen.getStringExtra("com.shadow.app.life.SUBJECT"))
        assertThrows(IllegalArgumentException::class.java){ page.copy(ref=dated).workspaceIntent(context,owner.copy(subjectId="another")) }
    }

    @Test fun workflowCardsAndJournalReceiptsOpenTheirExactNativeRecord() {
        val owner = ProductSession("owner-local", "subject_fixture", "https://life.example.com", "{}",
            issuer = "https://id.example.com", environmentId = "fixture", generation = 7)
        val context = RuntimeEnvironment.getApplication()
        val id = "record_workflow"
        for ((kind, screen, idKey) in listOf(
            Triple("workout_session", LifeTrainingActivity::class.java, "session"),
            Triple("workout_plan", LifeTrainingActivity::class.java, "plan"),
            Triple("return_case", LifeAfterSaleActivity::class.java, "case"),
            Triple("meal_plan", LifeKitchenActivity::class.java, "id"),
            Triple("recipe", LifeKitchenActivity::class.java, "id"),
            Triple("shopping_list", LifeKitchenActivity::class.java, "id"),
            Triple("food_stock_lot", LifeKitchenActivity::class.java, "id"),
            Triple("meal_plan_entry", LifeKitchenActivity::class.java, "childId"),
            Triple("shopping_item", LifeKitchenActivity::class.java, "childId"),
        )) {
            val parent = "parent_workflow".takeIf { kind == "meal_plan_entry" || kind == "shopping_item" }
            val ref = ResourceRef("life.$kind",id,owner.cardScope(),parent)
            val page = ResourcePage(ref, "显示名称可变", "", emptyList())
            val route = page.workspaceIntent(context,owner)
            assertEquals(screen.name,route.component?.className)
            assertEquals(id,route.getStringExtra(idKey))
            if (parent != null) assertEquals(parent,route.getStringExtra("id"))
            assertEquals(owner.accountId,route.getStringExtra("owner"))
            assertEquals(owner.generation,route.getLongExtra("generation",-1))
            assertEquals(ref,dayRecordForCard(kind,id,parent).cardRef()?.copy(lifeSourceScope = owner.cardScope()))
            assertThrows(IllegalArgumentException::class.java) { page.workspaceIntent(context,owner.copy(subjectId = "other_owner")) }
        }
    }

}
