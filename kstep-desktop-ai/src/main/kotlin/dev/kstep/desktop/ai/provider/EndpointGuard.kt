package dev.kstep.desktop.ai.provider

import java.net.URI

/**
 * The only way to a request address (ADR-0056 D3, ADR-0195): https, exactly the one host of the provider (no subdomain,
 * no userinfo), port empty or 443.
 */
internal object EndpointGuard {
    fun resolve(
        provider: AiProvider,
        path: String,
    ): URI {
        val uri = URI.create(provider.baseUrl + "/" + path.trimStart('/'))
        requireAllowed(uri, provider.host)
        return uri
    }

    fun requireAllowed(
        uri: URI,
        host: String,
    ) {
        check(
            uri.scheme == "https" &&
                uri.host == host &&
                uri.userInfo == null &&
                (uri.port == -1 || uri.port == 443),
        ) { "blocked host" }
    }
}
