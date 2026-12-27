package com.nuvio.app.core.auth

import io.github.jan.supabase.exceptions.BadRequestRestException
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AuthSessionErrorsTest {
    private suspend fun restError(error: String, description: String? = null): Exception {
        val response = HttpClient(MockEngine { respond("", HttpStatusCode.BadRequest) }) { expectSuccess = false }
            .get("https://example.com/rest/v1/user_settings") { header("User-Agent", "Nuvio") }
        return BadRequestRestException(error, response, description)
    }

    @Test
    fun databaseErrorsDoNotCountAsADeletedAccount() = runTest {
        assertFalse(restError("function sync_pull_x(integer) does not exist").isDeletedAccountError())
        assertFalse(restError("column user_id does not exist").isDeletedAccountError())
        assertFalse(restError("Could not find the table in the schema cache", "not found").isDeletedAccountError())
        assertFalse(restError("Not found").isDeletedAccountError())
        assertFalse(IllegalStateException("user not found").isDeletedAccountError())
    }

    @Test
    fun answersAboutTheUserCountAsADeletedAccount() = runTest {
        assertTrue(restError("User from sub claim in JWT does not exist").isDeletedAccountError())
        assertTrue(restError("user_not_found", "User not found").isDeletedAccountError())
        assertTrue(
            restError("insert or update on table \"library\" violates foreign key constraint \"library_user_id_fkey\"")
                .isDeletedAccountError(),
        )
    }
}
