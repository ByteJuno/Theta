package io.github.bytejuno.thetacore.appfunctions

import android.app.Application
import android.app.appsearch.GenericDocument
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class FunctionDocumentTest {
    @Test fun oldAndroidDoesNotRegisterTools() {
        assertTrue(appFunctionTools(RuntimeEnvironment.getApplication()).isEmpty())
    }

    @Test fun executionNeedsBothTogglesAndPermission() {
        val app = RuntimeEnvironment.getApplication()
        val shadow = shadowOf(app)
        val grant = "android.permission.EXECUTE_APP_FUNCTIONS"
        shadow.grantPermissions(grant)
        assertFalse(app.appFunctionAccess(false))
        app.setFunctionAccess(true, true)
        app.setFunctionAccess(false, true)
        assertFalse(app.appFunctionAccess(true))
        app.setFunctionAccess(true, true)
        assertTrue(app.appFunctionAccess(true))
        shadow.denyPermissions(grant)
        assertFalse(app.appFunctionAccess(true))
        app.setFunctionAccess(false, false)
        shadow.grantPermissions(grant)
        app.setFunctionAccess(false, true)
        assertFalse(app.appFunctionAccess(true))
    }

    @Test fun documentsRoundTripNestedTypesAndPrimitiveArrays() {
        val params = Json.parseToJsonElement("""{"name":"yes","x":42,"ratio":0.125,"flags":[true,false],"tags":["1","2"],"counts":[1,2],"scores":[1.5,2.5],"nested":{"x":true},"rows":[{"v":"a"},{"v":"b"}]}""").jsonObject
        val doc = parameterDocument(params)
        assertEquals(42L, doc.getPropertyLong("x"))
        assertEquals("yes", doc.getPropertyString("name"))
        assertEquals(params, documentJson(doc))
    }

    @Test fun resultOmitsBinaryAndNonFiniteAndLimitsRepeatedFields() {
        val doc = GenericDocument.Builder<GenericDocument.Builder<*>>("", "id", "result")
            .setPropertyBytes("binary", byteArrayOf(1, 2))
            .setPropertyDouble("invalid", Double.NaN)
            .setPropertyLong("values", *LongArray(80) { it.toLong() }).build()
        val out = documentJson(doc)
        assertFalse("binary" in out)
        assertFalse("invalid" in out)
        assertEquals(64, out.getValue("values").jsonArray.size)
        assertTrue(out.getValue("_truncated").jsonPrimitive.boolean)
    }
}
