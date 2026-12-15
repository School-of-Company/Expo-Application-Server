package team.startup.application

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import team.startup.application.domain.application.service.impl.AdminGroupMessageGateway
import team.startup.application.domain.application.service.impl.RegistrationGateway
import tools.jackson.databind.ObjectMapper

class OutboundInternalTokenConfigTests {
    // application.yaml을 그대로 읽어 APPLICATION_INTERNAL_TOKEN이 송신 토큰으로 대체되지 않는지 확인한다.
    private val runner =
        ApplicationContextRunner()
            .withInitializer(ConfigDataApplicationContextInitializer())
            .withBean(ObjectMapper::class.java, { ObjectMapper() })
            .withUserConfiguration(RegistrationGateway::class.java, AdminGroupMessageGateway::class.java)
            .withPropertyValues(
                "APPLICATION_INTERNAL_TOKEN=$SELF_TOKEN",
                // 신청 대상 토큰은 언제나 필요하다. 각 테스트가 하나씩 비워 본다.
                *REGISTRATION_TOKENS.values.toTypedArray(),
                *listOf("EXPO", "USER", "NOTIFICATION")
                    .flatMap {
                        listOf(
                            "APPLICATION_ADMIN_GROUP_MESSAGE_${it}_URL=",
                            "APPLICATION_ADMIN_GROUP_MESSAGE_${it}_INTERNAL_TOKEN=",
                        )
                    }.toTypedArray(),
            )

    @Test
    fun `unconfigured admin group messaging starts without its target tokens`() {
        runner.run { assertNull(it.startupFailure) }
    }

    @Test
    fun `registration fails at startup for each missing target token instead of using the self token`() {
        REGISTRATION_TOKENS.keys.forEach { missing ->
            runner
                // 테스트 classpath의 config/application.yaml이 env 자리표시자보다 앞서므로 속성 키를 직접 비운다.
                .withPropertyValues("application.registration.${missing.lowercase()}-internal-token=")
                .run { assertStartupFailure(it.startupFailure, "APPLICATION_REGISTRATION_${missing}_INTERNAL_TOKEN") }
        }
    }

    @Test
    fun `admin group messaging requires the token of every configured target only`() {
        val targets = listOf("EXPO", "USER", "NOTIFICATION")
        targets.forEach { missing ->
            runner
                .withPropertyValues(
                    *targets.map { "APPLICATION_ADMIN_GROUP_MESSAGE_${it}_URL=http://127.0.0.1:1" }.toTypedArray(),
                    *targets
                        .filter { it != missing }
                        .map { "APPLICATION_ADMIN_GROUP_MESSAGE_${it}_INTERNAL_TOKEN=$it-token" }
                        .toTypedArray(),
                ).run { assertStartupFailure(it.startupFailure, "APPLICATION_ADMIN_GROUP_MESSAGE_${missing}_INTERNAL_TOKEN") }
        }
        runner
            .withPropertyValues(
                "APPLICATION_ADMIN_GROUP_MESSAGE_NOTIFICATION_URL=http://127.0.0.1:1",
                "APPLICATION_ADMIN_GROUP_MESSAGE_NOTIFICATION_INTERNAL_TOKEN=notification-token",
            ).run { assertNull(it.startupFailure) }
    }

    private fun assertStartupFailure(
        failure: Throwable?,
        setting: String,
    ) {
        assertNotNull(failure)
        val messages = generateSequence(failure) { it.cause }.mapNotNull { it.message }.toList()
        assertTrue(messages.any { it.contains(setting) }, messages.toString())
        assertFalse(messages.any { message -> SECRETS.any(message::contains) }, messages.toString())
    }

    private companion object {
        const val SELF_TOKEN = "application-self-token"
        val REGISTRATION_TOKENS =
            listOf("EXPO", "FORM", "USER").associateWith { "APPLICATION_REGISTRATION_${it}_INTERNAL_TOKEN=${it.lowercase()}-token" }
        val SECRETS = listOf(SELF_TOKEN, "expo-token", "form-token", "user-token", "EXPO-token", "USER-token", "NOTIFICATION-token")
    }
}
