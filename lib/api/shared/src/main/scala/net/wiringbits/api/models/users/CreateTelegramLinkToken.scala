package net.wiringbits.api.models.users

import net.wiringbits.api.models.*
import net.wiringbits.common.models.{Password, TelegramLinkToken}
import play.api.libs.json.{Format, Json}
import sttp.tapir.{Schema, SchemaType}

object CreateTelegramLinkToken {

  case class Request(password: Password)

  case class Response(token: TelegramLinkToken)

  implicit val createTelegramLinkTokenRequestFormat: Format[Request] = Json.format[Request]
  implicit val createTelegramLinkTokenRequestSchema: Schema[Request] = Schema
    .derived[Request]
    .name(Schema.SName("CreateTelegramLinkTokenRequest"))
    .description("The current password, required to confirm this sensitive action")
  implicit val telegramLinkTokenSchema: Schema[TelegramLinkToken] = Schema(SchemaType.SString())
  implicit val createTelegramLinkTokenResponseFormat: Format[Response] = Json.format[Response]
  implicit val createTelegramLinkTokenResponseSchema: Schema[Response] = Schema
    .derived[Response]
    .name(Schema.SName("CreateTelegramLinkTokenResponse"))
    .description("Response with the generated Telegram link token")
}
