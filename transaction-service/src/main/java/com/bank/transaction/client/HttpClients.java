package com.bank.transaction.client;

import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.ClientHttpRequestFactorySettings;
import org.springframework.http.client.ClientHttpRequestFactory;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Every outbound call gets explicit timeouts. The JDK default read timeout is "wait forever".
 * HTTP/1.1 is pinned because the JDK client otherwise attempts an h2c upgrade on plain http,
 * which some servers and proxies handle badly (seen in tests as RST_STREAM resets).
 */
public final class HttpClients {
    private HttpClients() { }

    public static ClientHttpRequestFactory withTimeouts(Duration connect, Duration read) {
        return ClientHttpRequestFactoryBuilder.jdk()
                .withHttpClientCustomizer(client -> client.version(HttpClient.Version.HTTP_1_1))
                .build(
                ClientHttpRequestFactorySettings.defaults().withConnectTimeout(connect).withReadTimeout(read));
    }
}
