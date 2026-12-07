package com.skilledservices.platform.communication.infrastructure.push

import com.google.auth.oauth2.GoogleCredentials
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.AndroidConfig
import com.google.firebase.messaging.AndroidNotification
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingException
import com.google.firebase.messaging.Message
import com.google.firebase.messaging.MessagingErrorCode
import com.google.firebase.messaging.Notification
import com.skilledservices.platform.communication.application.PushDelivery
import com.skilledservices.platform.communication.application.PushGateway
import com.skilledservices.platform.communication.application.PushResult
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

@Component
class FirebasePushGateway(
    @param:Value("\${platform.push.project-id}") private val projectId: String,
) : PushGateway {
    private val log = LoggerFactory.getLogger(javaClass)
    private val app = lazy {
        val options = FirebaseOptions.builder()
            .setProjectId(projectId)
            .setCredentials(GoogleCredentials.getApplicationDefault())
            .setConnectTimeout(4000)
            .setReadTimeout(4000)
            .build()
        FirebaseApp.initializeApp(options, "lenny-android-push")
    }

    override fun validate(): Boolean = try {
        messaging().send(Message.builder().setTopic("lenny-fcm-readiness-check").putData("check", "readiness").build(), true)
        true
    } catch (exception: FirebaseMessagingException) {
        log.warn("FCM validation failed with {}", exception.messagingErrorCode ?: exception.errorCode)
        false
    } catch (exception: Exception) {
        log.warn("FCM validation failed with {}", exception.javaClass.simpleName)
        false
    }

    override fun send(delivery: PushDelivery): PushResult = try {
        val id = delivery.key.notificationId.toString()
        val message = Message.builder()
            .setFid(delivery.key.installationId)
            .setNotification(Notification.builder().setTitle("New message").setBody("You have a new Lenny message.").build())
            .setAndroidConfig(AndroidConfig.builder().setTtl(3_600_000)
                .setNotification(AndroidNotification.builder().setChannelId("messages").setTag(id).build())
                .build())
            .putData("type", "MESSAGE_RECEIVED")
            .putData("conversationId", delivery.conversationId.toString())
            .putData("accountId", delivery.accountId.toString())
            .putData("notificationId", id)
            .build()
        messaging().send(message)
        PushResult.ACCEPTED
    } catch (exception: FirebaseMessagingException) {
        val code = exception.messagingErrorCode
        if (code != MessagingErrorCode.UNREGISTERED) log.warn("FCM send failed with {}", code ?: exception.errorCode)
        when (code) {
            MessagingErrorCode.UNREGISTERED -> PushResult.UNREGISTERED
            MessagingErrorCode.INVALID_ARGUMENT, MessagingErrorCode.SENDER_ID_MISMATCH -> PushResult.REJECTED
            else -> PushResult.RETRY
        }
    } catch (exception: Exception) {
        log.warn("FCM send failed with {}", exception.javaClass.simpleName)
        PushResult.RETRY
    }

    private fun messaging(): FirebaseMessaging = FirebaseMessaging.getInstance(app.value)

    @PreDestroy
    fun close() {
        if (app.isInitialized()) app.value.delete()
    }
}
