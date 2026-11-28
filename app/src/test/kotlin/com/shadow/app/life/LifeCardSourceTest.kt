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
        assertEquals("Weight", page.copy(ref = ResourceRef.weightTrend.copy(lifeSourceScope = owner.cardScope()))
            .workspaceIntent(context, owner).getStringExtra(LifeWorkspaceActivity.PAGE))
    }
}
