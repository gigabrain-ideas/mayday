package mayday.provisioning

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.jsonObject
import mayday.adapters.auth.OidcClient
import mayday.shared.domain.model.JSON

class GroupClaimTest {
    private fun claims(json: String) = JSON.parseToJsonElement(json).jsonObject

    @Test
    fun `the groups claim is read from a list, a nested path or a string`() {
        assertEquals(setOf("a", "b"), OidcClient.groups(claims("""{"groups":["a","b"," "]}"""), "groups"))
        assertEquals(setOf("ops"), OidcClient.groups(claims("""{"realm_access":{"roles":["ops"]}}"""), "realm_access.roles"))
        assertEquals(setOf("a", "b"), OidcClient.groups(claims("""{"groups":"a,b"}"""), "groups"))
        assertEquals(emptySet(), OidcClient.groups(claims("""{"groups":[]}"""), "groups"))
    }

    @Test
    fun `a missing claim means no groups because providers leave it out for users without groups`() {
        assertEquals(emptySet(), OidcClient.groups(claims("""{"sub":"x"}"""), "groups"))
        assertEquals(emptySet(), OidcClient.groups(claims("""{"realm_access":{}}"""), "realm_access.roles"))
    }

    @Test
    fun `a blank claim name or a group overage means unknown groups, not no groups`() {
        assertNull(OidcClient.groups(claims("""{"groups":["a"]}"""), " "))
        assertNull(OidcClient.groups(claims("""{"_claim_names":{"groups":"src1"},"_claim_sources":{"src1":{"endpoint":"https://graph"}}}"""), "groups"))
    }
}
