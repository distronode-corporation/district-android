// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.core.data

import com.distronode.districtai.core.model.ContactMutationResponse
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.core.network.UpdateContactRequest
import com.distronode.districtai.core.network.testing.FakeDistrictApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `ContactsRepository.rename`: the name goes out, and nothing else of the contact.
 *
 * ⚠️ `contacts/update` writes only the keys the body carries. A column sent back from the contact on
 * screen is as old as the last read, and would replace a newer value.
 */
class ContactsRenameRepositoryTest {

    private fun api() = FakeDistrictApi().apply {
        mutationResult = ApiResult.Success(ContactMutationResponse(success = true))
    }

    @Test
    fun `a rename sends the name alone`() = runTest {
        val api = api()

        val result = ContactsRepository(api).rename("ws-1", "c1", "Ada L")

        assertTrue(result is ApiResult.Success)
        // ⛔ `workspaceId` IS MANDATORY ON THIS ROUTE: without it Prisma dropped the tenant filter.
        assertEquals(
            listOf(UpdateContactRequest(workspaceId = "ws-1", contactId = "c1", name = "Ada L")),
            api.contactUpdates,
        )
    }

    @Test
    fun `a 200 that does not affirm success is not a saved contact`() = runTest {
        // ⚠️ `{success}` IS THE ENTIRE PAYLOAD of this route, so the flag is all there is to check.
        val api = api().apply {
            mutationResult = ApiResult.Success(ContactMutationResponse(success = false))
        }

        val result = ContactsRepository(api).rename("ws-1", "c1", "Ada L")

        assertTrue(result is ApiResult.DecodeFailure)
    }

    @Test
    fun `a 409 is surfaced rather than swallowed`() = runTest {
        // ⚠️ One contact per phone and per lowercased email per workspace, so editing onto an address
        // another contact holds is a DUPLICATE, which the operator can act on.
        val api = api().apply {
            mutationResult = ApiResult.HttpFailure(
                status = 409,
                message = "Another contact in this workspace already uses this phone number.",
            )
        }

        val result = ContactsRepository(api).rename("ws-1", "c1", "Ada L")

        assertEquals(409, (result as ApiResult.HttpFailure).status)
    }
}
