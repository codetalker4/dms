package com.distribution.mobile

import com.distribution.mobile.core.CreateUser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class CreateUserSerializationTest {
    @Test fun roleIsSentForBothUserTypes() {
        val json = Json { ignoreUnknownKeys = true }
        for (role in listOf("DeliveryExecutive", "Manager")) {
            val request = CreateUser("Test User", "testuser", "+919876543210", "Password123!", role)
            val body = json.parseToJsonElement(json.encodeToString(CreateUser.serializer(), request)).jsonObject
            assertEquals(role, body.getValue("role").jsonPrimitive.content)
        }
    }
}
