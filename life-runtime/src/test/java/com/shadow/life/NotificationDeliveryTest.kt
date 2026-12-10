package com.shadow.life

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Test

class NotificationDeliveryTest {
    @Test fun onlyDueUnreadRemindersArePostedAndSnoozeCanRingAgain() {
        val row = JSONObject().put("read_state", "unread").put("delivery_state", "ready")
        assertEquals(1, notificationDeliveryAttempt(row, "this_device"))
        val previous = JSONObject().put("installation_id", "this_device").put("state", "delivered")
            .put("attempt", 1).put("updated_at","2026-11-13T05:00:00Z")
        row.put("deliveries", JSONArray().put(previous))
        assertNull(notificationDeliveryAttempt(row, "this_device"))
        assertEquals(1, notificationDeliveryAttempt(row, "other_device"))
        row.put("state", "snoozed").put("snoozed_until", "2026-11-13T06:30:00Z").put("delivery_state", "snoozed")
        assertNull(notificationDeliveryAttempt(row, "this_device"))
        row.put("delivery_state", "ready")
        assertEquals(2, notificationDeliveryAttempt(row, "this_device"))
        previous.put("updated_at", "2026-11-13T06:31:00Z")
        assertNull(notificationDeliveryAttempt(row, "this_device"))
        row.put("read_state", "read")
        assertNull(notificationDeliveryAttempt(row, "other_device"))
    }

    @Test fun retryAndLateReceiptUseTheSameKeyWhileEachSnoozeStartsANewDelivery() {
        val row = JSONObject().put("id", "notice_1").put("state", "pending")
        val first = notificationDeliveryCommandId(row, "device")
        assertEquals(first, notificationDeliveryCommandId(row, "device"))
        assertNotEquals(first, notificationDeliveryCommandId(row, "second_device"))
        row.put("state", "snoozed").put("snoozed_until", "2026-12-10T00:00:00Z")
        val snoozed = notificationDeliveryCommandId(row, "device")
        assertNotEquals(first, snoozed)
        row.put("deliveries", JSONArray().put(JSONObject().put("attempt", 1).put("state", "delivered")))
        assertEquals(snoozed, notificationDeliveryCommandId(row, "device"))
        row.put("snoozed_until", "2026-12-10T00:15:00Z")
        assertNotEquals(snoozed, notificationDeliveryCommandId(row, "device"))
    }
}
