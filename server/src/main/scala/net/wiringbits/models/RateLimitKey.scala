package net.wiringbits.models

/** `entryName` (the case name) is the value stored in the `rate_limit_window.key` column. */
enum RateLimitKey extends DbEnum {
  case Bedrock

  /** Always used with a subject (the user id), see `RateLimiter.tryAcquire`. */
  case PasswordCheck
}

object RateLimitKey extends DbEnum.Companion[RateLimitKey]
