package net.wiringbits.api.models.auth

import play.api.libs.json.{Format, Json}
import sttp.tapir.Schema

object RevokeSession {
  case class Response(noData: String = "")

  implicit val revokeSessionResponseFormat: Format[Response] = Json.format[Response]

  implicit val revokeSessionResponseSchema: Schema[Response] = Schema
    .derived[Response]
    .name(Schema.SName("RevokeSessionResponse"))
    .description("Response after revoking one of the user's other sessions")
}
