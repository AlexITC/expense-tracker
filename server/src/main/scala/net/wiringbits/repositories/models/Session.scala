package net.wiringbits.repositories.models

import java.time.Instant
import java.util.UUID

case class Session(
    id: UUID,
    userId: UUID,
    tokenHash: String,
    startedAt: Instant,
    expiresOn: Instant,
    lastSeenAt: Instant
)
