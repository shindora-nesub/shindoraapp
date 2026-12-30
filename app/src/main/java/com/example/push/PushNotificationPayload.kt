package com.example.push

data class PushNotificationPayload(
    val title: String,
    val body: String,
    val url: String? = null,
    val imageUrl: String? = null
)
