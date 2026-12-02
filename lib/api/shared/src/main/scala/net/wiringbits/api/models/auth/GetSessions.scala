package net.wiringbits.api.models.auth

import net.wiringbits.api.models.*
import play.api.libs.json.{Format, Json}
import sttp.tapir.Schema

import java.time.Instant
import java.util.UUID

object GetSessions {
  case class Session(id: UUID, startedAt: Instant, lastSeenAt: Instant, expiresOn: Instant, current: Boolean)

  case class Response(data: List[Session])

  implicit val getSessionsSessionFormat: Format[Session] = Json.format[Session]
  implicit val getSessionsResponseFormat: Format[Response] = Json.format[Response]

  implicit val getSessionsSessionSchema: Schema[Session] = Schema
    .derived[Session]
    .name(Schema.SName("GetSessionsSession"))
    .description("An active session of the authenticated user")
  implicit val getSessionsResponseSchema: Schema[Response] = Schema
    .derived[Response]
    .name(Schema.SName("GetSessionsResponse"))
    .description("The active sessions of the authenticated user")
}
