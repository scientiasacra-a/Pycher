package com.pycher.data.network

import java.net.InetAddress
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps

/** Per-app DNS choices. The provider endpoints and bootstrap addresses are intentionally explicit. */
enum class DnsProvider(
    val label: String,
    val description: String,
    internal val dohUrl: String?,
    internal val bootstrapIps: List<String> = emptyList(),
) {
    SYSTEM("System DNS", "Use the device network resolver", null),
    CLOUDFLARE("Cloudflare", "Encrypted DNS · 1.1.1.1", "https://cloudflare-dns.com/dns-query", listOf("1.1.1.1", "1.0.0.1")),
    GOOGLE("Google", "Encrypted DNS · Google Public DNS", "https://dns.google/dns-query", listOf("8.8.8.8", "8.8.4.4")),
    ADGUARD("AdGuard", "Encrypted DNS · AdGuard DNS", "https://dns.adguard-dns.com/dns-query", listOf("94.140.14.14", "94.140.15.15"));

    companion object {
        fun fromName(name: String?): DnsProvider = entries.firstOrNull { it.name == name } ?: SYSTEM
    }
}

/**
 * The one DNS object attached to every application OkHttp client. Its delegate is volatile so a Settings change
 * affects the next lookup without rebuilding RPC, API, or updater clients. DoH failures fall back to the system
 * resolver. Provider hostnames are reached through hardcoded bootstrap IPs, never the system resolver.
 */
object AppDns : Dns {
    private data class ResolverState(val provider: DnsProvider, val dns: Dns)

    @Volatile private var state = ResolverState(DnsProvider.SYSTEM, Dns.SYSTEM)

    fun select(next: DnsProvider) {
        if (state.provider == next) return
        state = ResolverState(next, next.dohUrl?.let { buildDoh(next) } ?: Dns.SYSTEM)
    }

    fun selected(): DnsProvider = state.provider

    override fun lookup(hostname: String): List<InetAddress> {
        val snapshot = state
        return try {
            snapshot.dns.lookup(hostname)
        } catch (_: Exception) {
            if (snapshot.dns === Dns.SYSTEM) throw java.net.UnknownHostException(hostname)
            Dns.SYSTEM.lookup(hostname)
        }
    }

    private fun buildDoh(provider: DnsProvider): Dns {
        val transport = OkHttpClient.Builder()
            .callTimeout(8, TimeUnit.SECONDS)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .dns(Dns.SYSTEM)
            .build()
        return DnsOverHttps.Builder()
            .client(transport)
            .url(provider.dohUrl!!.toHttpUrl())
            .bootstrapDnsHosts(provider.bootstrapIps.map(::numericAddress))
            .includeIPv6(false)
            .build()
    }

    private fun numericAddress(ip: String): InetAddress =
        InetAddress.getByAddress(ip, ip.split('.').map(String::toInt).map(Int::toByte).toByteArray())
}
