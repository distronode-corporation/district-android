// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.core.network

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

/**
 * The wire body of `PATCH /api/district/contacts/update`.
 *
 * ⛔ THE BODY'S KEY SET IS THE CONTRACT. The route writes the columns whose key is present and leaves
 * the others as they are, and the two whose wire name differs from the column
 * (`linkedin` for `socialHandles.linkedin`, `contextSummary` for `latestContextSummary`) are silently
 * ignored under any other spelling. Nothing server-side pins a REQUEST body, so this does.
 *
 * ⚠️ Driven over real HTTP through MockWebServer for the reason `HqRequestBodyTest` states: the
 * `explicitNulls = false` encoder that decides these shapes is private to HttpDistrictApi.kt.
 */
class ContactUpdateRequestTest {

    private lateinit var server: MockWebServer
    private lateinit var refreshApi: FakeRefreshApi

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        refreshApi = FakeRefreshApi().apply { rotating() }
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun api(): DistrictApi = HttpDistrictApi(testApiClient(server, refreshApi))

    private fun recordedBody(): JsonObject {
        val recorded = server.takeRequest()
        assertEquals("PATCH", recorded.method)
        assertEquals("/api/district/contacts/update", recorded.url.encodedPath)
        return Json.parseToJsonElement(recorded.body?.utf8().orEmpty()) as JsonObject
    }

    @Test
    fun `every populated column reaches the wire under the route's own key names`() = runTest {
        server.enqueue(MockResponse(code = 200, body = """{"success":true}"""))

        api().updateContact(
            UpdateContactRequest(
                workspaceId = "ws-1",
                contactId = "c1",
                name = "Ada L",
                phoneNumber = "+14165550142",
                email = "ada@contract.test",
                linkedin = "in/ada",
                contextSummary = "Asked about Thursday.",
                budget = "5000",
                timeline = "Q4",
                website = "https://ada.test",
            ),
        )

        val body = recordedBody()
        assertEquals(
            mapOf(
                "workspaceId" to "ws-1",
                "contactId" to "c1",
                "name" to "Ada L",
                "phoneNumber" to "+14165550142",
                "email" to "ada@contract.test",
                "linkedin" to "in/ada",
                "contextSummary" to "Asked about Thursday.",
                "budget" to "5000",
                "timeline" to "Q4",
                "website" to "https://ada.test",
            ),
            body.mapValues { (it.value as JsonPrimitive).content },
        )
    }

    @Test
    fun `a null column is omitted, which leaves it as it is`() = runTest {
        // ⛔ `explicitNulls = false` drops the key. An explicit null would CLEAR the column.
        server.enqueue(MockResponse(code = 200, body = """{"success":true}"""))

        api().updateContact(
            UpdateContactRequest(workspaceId = "ws-1", contactId = "c1", name = "Ada", phoneNumber = "+14165550142"),
        )

        val body = recordedBody()
        assertFalse(body.containsKey("email"))
        assertFalse(body.containsKey("linkedin"))
        assertEquals("+14165550142", (body["phoneNumber"] as JsonPrimitive).content)
    }
}
