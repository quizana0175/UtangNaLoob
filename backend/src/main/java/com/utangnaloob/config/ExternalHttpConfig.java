package com.utangnaloob.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * The one HTTP client used for every outbound call (Stripe, PayMongo, Resend, Brevo, Twilio, Cloudinary).
 * Connect timeout: external.http.connect-timeout-ms. Each request also sets external.http.read-timeout-ms,
 * so a slow provider cannot hold a request thread for long.
 */
@Configuration
public class ExternalHttpConfig {

    @Bean
    public HttpClient externalHttpClient(@Value("${external.http.connect-timeout-ms:5000}") long connectTimeoutMs) {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }
}
