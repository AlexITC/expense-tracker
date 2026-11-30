package net.wiringbits.util

import java.security.{MessageDigest, SecureRandom}
import java.util.{Base64, HexFormat}

object SessionTokens {

  private val secureRandom = new SecureRandom()

  def generate(): String = {
    val bytes = new Array[Byte](32)
    secureRandom.nextBytes(bytes)
    Base64.getUrlEncoder.withoutPadding().encodeToString(bytes)
  }

  def hash(token: String): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes("UTF-8")))
}
