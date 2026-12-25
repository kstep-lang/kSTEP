package dev.kstep.desktop.ai.provider

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.net.URI

class EndpointGuardTest :
    FunSpec({
        val host = AiProvider.ANTHROPIC.host

        test("the path is resolved against the fixed https host") {
            EndpointGuard.resolve(AiProvider.ANTHROPIC, "v1/messages").toString() shouldBe
                "https://api.anthropic.com/v1/messages"
            EndpointGuard.resolve(AiProvider.ANTHROPIC, "/v1/messages").toString() shouldBe
                "https://api.anthropic.com/v1/messages"
        }

        test("the fixed host is allowed with no port or port 443") {
            EndpointGuard.requireAllowed(URI.create("https://api.anthropic.com/v1/messages"), host)
            EndpointGuard.requireAllowed(URI.create("https://api.anthropic.com:443/v1/messages"), host)
        }

        test("any other scheme, host, userinfo or port is refused") {
            listOf(
                "http://api.anthropic.com/v1/messages",
                "https://evil.api.anthropic.com/v1/messages",
                "https://api.anthropic.com.evil.example/v1/messages",
                "https://user@api.anthropic.com/v1/messages",
                "https://api.anthropic.com@evil.example/v1/messages",
                "https://api.anthropic.com:8443/v1/messages",
                "https://anthropic.com/v1/messages",
                "v1/messages",
            ).forEach {
                shouldThrow<IllegalStateException> { EndpointGuard.requireAllowed(URI.create(it), host) }
            }
        }
    })
