package com.skilledservices.platform.communication.infrastructure.websocket

import com.skilledservices.platform.shared.config.CorsProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.web.socket.config.annotation.EnableWebSocket
import org.springframework.web.socket.config.annotation.WebSocketConfigurer
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry

@Configuration
@EnableWebSocket
class ChatSocketConfiguration(
    private val handler: ChatSocketHandler,
    private val cors: CorsProperties,
) : WebSocketConfigurer {
    override fun registerWebSocketHandlers(registry: WebSocketHandlerRegistry) {
        registry.addHandler(handler, "/api/v1/me/chat-stream")
            .setAllowedOrigins(*cors.allowedOrigins.toTypedArray())
    }

    @Bean
    fun chatSocketExecutor() = ThreadPoolTaskExecutor().apply {
        corePoolSize = 2
        maxPoolSize = 4
        queueCapacity = 128
        setThreadNamePrefix("chat-socket-")
    }
}
