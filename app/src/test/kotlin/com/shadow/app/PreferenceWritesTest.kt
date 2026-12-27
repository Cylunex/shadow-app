package com.shadow.app

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test

class PreferenceWritesTest {
    @Test fun commitChangesReturnsTheDiskResultForOneAtomicEdit() {
        for (persisted in listOf(false, true)) {
            val calls = mutableListOf<String>()
            val editor = proxy<SharedPreferences.Editor> { receiver, name ->
                calls += name
                when (name) {
                    "putString", "remove" -> receiver
                    "commit" -> persisted
                    else -> error("Unexpected editor call $name")
                }
            }
            val preferences = proxy<SharedPreferences> { _, name ->
                check(name == "edit")
                calls += name
                editor
            }
            val result = preferences.commitChanges {
                putString("draft", "updated")
                remove("previous")
            }
            assertEquals(persisted, result)
            assertEquals(listOf("edit", "putString", "remove", "commit"), calls)
        }
    }

    private inline fun <reified T> proxy(crossinline call: (Any, String) -> Any): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { receiver, method, _ ->
            call(receiver, method.name)
        } as T
}
