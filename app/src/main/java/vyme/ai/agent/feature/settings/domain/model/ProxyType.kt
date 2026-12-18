package vyme.ai.agent.feature.settings.domain.model

/**
 * Proxy protocol type: HTTP (CONNECT tunnel, can proxy all http/https traffic) or SOCKS5 (TCP level forwarding).
 * Placed at the domain layer: referenced by both the global proxy (ProxySettingsRepository) and the provider-level proxy (AIProviderConfig).
 */
enum class ProxyType {
    HTTP, SOCKS5
}
