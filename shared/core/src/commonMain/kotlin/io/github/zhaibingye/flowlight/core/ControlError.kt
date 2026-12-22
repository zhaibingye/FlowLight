package io.github.zhaibingye.flowlight.core

/** Public FLP reasons. Never include the peer's error text or payload in a diagnostic. */
enum class ControlError { VERSION, UNSUPPORTED, BAD_STATE, BAD_FRAME, CODEC, EXPIRED, REVOKED }
