package com.shadow.life

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], application=android.app.Application::class)
class CaptureDiagnosticsTest {
    @Test fun onlySampleReceiptsAdvanceTheirOwnType() {
        fun type(json:String)=healthSampleType(JSONObject(json))
        assertNull(type("""{"record_type":"sleep","records":[]}"""))
        assertNull(type("""{"record_type":"sleep","records":[{"change_kind":"delete"}]}"""))
        assertNull(type("""{"record_type":"body","change_kind":"upsert","payload":{"observations":[{"metric_key":"height"}]}}"""))
        assertEquals("body",type("""{"record_type":"body","change_kind":"upsert","payload":{"observations":[{"metric_key":"weight"}]}}"""))
        assertEquals("sleep",type("""{"record_type":"sleep","records":[{"change_kind":"delete"},{"change_kind":"upsert","payload":{}}]}"""))
        assertEquals("workout",type("""{"record_type":"workout","change_kind":"upsert","payload":{}}"""))
        assertNull(type("""{"record_type":"archive","change_kind":"upsert","payload":{}}"""))
    }
}
