package app.vitranslator.phone

import app.vitranslator.phone.run.MlTranslate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class MlTranslateTest {
    @Test
    fun deepLUsesFreeOrPaidEndpointFromKeySuffix() {
        assertEquals("https://api-free.deepl.com/v2/translate", MlTranslate.deepLEndpoint("key:fx"))
        assertEquals("https://api.deepl.com/v2/translate", MlTranslate.deepLEndpoint("key"))
    }

    @Test
    fun deepLRequestsArabicAndReadsFirstTranslation() {
        val request = JSONObject(MlTranslate.deepLRequest("Get in the car"))
        assertEquals("EN", request.getString("source_lang"))
        assertEquals("AR", request.getString("target_lang"))
        assertEquals("Get in the car", request.getJSONArray("text").getString(0))
        assertEquals("اركب السيارة", MlTranslate.deepLTranslation("""{"translations":[{"text":" اركب السيارة " }]}"""))
    }
}
