package net.wiringbits.api.models.auth

import net.wiringbits.api.models.*
import play.api.libs.json.{Format, Json}
import sttp.tapir.Schema

import java.time.Instant

object ExtendSession {
  case class Response(expiresOn: Instant)

  implicit val extendSessionResponseFormat: Format[Response] = Json.format[Response]

  implicit val extendSessionResponseSchema: Schema[Response] = Schema
    .derived[Response]
    .name(Schema.SName("ExtendSessionResponse"))
    .description("Response after extending the current session, with its new expiry")
}
