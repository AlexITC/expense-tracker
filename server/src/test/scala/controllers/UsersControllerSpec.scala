package controllers

import com.dimafeng.testcontainers.PostgreSQLContainer
import controllers.common.PlayPostgresSpec
import net.wiringbits.api.models.auth.Login
import net.wiringbits.api.models.users.{
  CreateMcpToken,
  CreateTelegramLinkToken,
  ForgotPassword,
  ResetPassword,
  SendEmailVerificationToken,
  UpdatePassword,
  VerifyEmail
}
import net.wiringbits.apis.models.EmailRequest
import net.wiringbits.apis.{EmailApi, ReCaptchaApi}
import net.wiringbits.common.models.*
import net.wiringbits.config.UserTokensConfig
import net.wiringbits.repositories.UserTokensRepository
import net.wiringbits.repositories.models.{UserTokenType, UserToken as DbUserToken}
import net.wiringbits.util.{TokenGenerator, TokensHelper}
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.*
import org.scalatestplus.mockito.MockitoSugar
import play.api.inject
import play.api.inject.guice.GuiceApplicationBuilder
import utils.LoginUtils
import utils.RandomData.randomEmail

import java.time.{Clock, Instant}
import java.time.temporal.ChronoUnit
import java.util.UUID
import scala.concurrent.Future

class UsersControllerSpec extends PlayPostgresSpec with LoginUtils with MockitoSugar {

  def userTokensRepository: UserTokensRepository = app.injector.instanceOf(classOf[UserTokensRepository])

  private val clock = mock[Clock]
  when(clock.instant).thenReturn(Instant.now().truncatedTo(ChronoUnit.MICROS))

  private val tokenGenerator = mock[TokenGenerator]

  private val emailApi = mock[EmailApi]
  when(emailApi.sendEmail(any[EmailRequest]())).thenReturn(Future.unit)

  private val captchaApi = mock[ReCaptchaApi]
  when(captchaApi.verify(any[Captcha]())).thenReturn(Future.successful(true))

  def userTokensConfig: UserTokensConfig = app.injector.instanceOf(classOf[UserTokensConfig])

  override def guiceApplicationBuilder(container: PostgreSQLContainer): GuiceApplicationBuilder =
    super
      .guiceApplicationBuilder(container)
      .overrides(
        inject.bind[EmailApi].to(emailApi),
        inject.bind[ReCaptchaApi].to(captchaApi),
        inject.bind[Clock].to(clock),
        inject.bind[TokenGenerator].to(tokenGenerator)
      )

  private def createHMACToken(token: UUID): String = {
    TokensHelper.doHMACSHA1(token.toString.getBytes, app.injector.instanceOf[UserTokensConfig].hmacSecret)
  }

  "POST /users" should {
    "return the email verification token after creating a user" in withApiClient { implicit client =>
      val name = Name.trusted("wiringbits")
      val email = randomEmail()

      val verificationToken = UUID.randomUUID()
      when(tokenGenerator.next()).thenReturn(verificationToken)

      val response = createUser(nameMaybe = Some(name), emailMaybe = Some(email)).futureValue
      val token = userTokensRepository
        .find(response.id)
        .futureValue
        .find(_.tokenType == UserTokenType.EmailVerification)
        .value

      response.name must be(name)
      response.email must be(email)
      token.token must be(createHMACToken(verificationToken))
    }

    "fail when the email is already taken" in withApiClient { implicit client =>
      val email = randomEmail()
      createUser(emailMaybe = Some(email)).futureValue

      val error = createUser(emailMaybe = Some(email)).expectError
      error must be("The email is not available")
    }

    "fail when the captcha isn't valid" in withApiClient { implicit client =>
      when(captchaApi.verify(any[Captcha]())).thenReturn(Future.successful(false))
      val error = createUser().expectError

      error must be("Invalid captcha, try again")

      when(captchaApi.verify(any[Captcha]())).thenReturn(Future.successful(true))
    }
  }

  "POST /users/verify-email" should {
    "success on verifying user's email" in withApiClient { implicit client =>
      val name = Name.trusted("wiringbits")
      val email = randomEmail()
      val response = createVerifyLoginUser(tokenGenerator, nameMaybe = Some(name), emailMaybe = Some(email)).futureValue

      response.name must be(name)
      response.email must be(email)
    }

    "delete the verification token after successful email confirmation" in withApiClient { implicit client =>
      val user = createVerifyLoginUser(tokenGenerator).futureValue

      userTokensRepository.find(user.id).futureValue must be(empty)
    }

    "fail when trying to verify an already verified user's email" in withApiClient { implicit client =>
      val user = createVerifyLoginUser(tokenGenerator).futureValue

      val token = UUID.randomUUID()

      val error = client
        .verifyEmail(VerifyEmail.Request(UserToken(user.id, token)))
        .expectError

      error must be(s"User email is already verified")
    }

    "fail when the token is a reset password token" in withApiClient { implicit client =>
      val user = createUser().futureValue

      val resetToken = UUID.randomUUID()
      userTokensRepository
        .create(
          DbUserToken.Create(
            id = UUID.randomUUID(),
            token = createHMACToken(resetToken),
            tokenType = UserTokenType.ResetPassword,
            createdAt = Instant.now(),
            expiresAt = Instant.now().plus(1, ChronoUnit.DAYS),
            userId = user.id
          )
        )
        .futureValue

      val error = client
        .verifyEmail(VerifyEmail.Request(UserToken(user.id, resetToken)))
        .expectError

      error must be(s"Token for user ${user.id} wasn't found")
    }
  }

  "POST /forgot-password" should {
    "create the reset password token after the user's request to reset their password" in withApiClient {
      implicit client =>
        val email = randomEmail()
        createVerifyLoginUser(tokenGenerator, emailMaybe = Some(email)).futureValue

        val forgotPasswordRequest = ForgotPassword.Request(email, Captcha.trusted("test"))
        val response = client.forgotPassword(forgotPasswordRequest).futureValue

        response must be(ForgotPassword.Response())
    }

    "ignore the request when the user tries to reset a password for nonexistent email" in withApiClient { client =>
      val email = randomEmail()
      val forgotPasswordRequest = ForgotPassword.Request(email, Captcha.trusted("test"))

      val response = client.forgotPassword(forgotPasswordRequest).futureValue

      response must be(ForgotPassword.Response())
    }

    "fail when the user tries to reset a password without their email verification step" in withApiClient {
      implicit client =>
        val email = randomEmail()
        createUser(emailMaybe = Some(email)).futureValue

        val forgotPasswordRequest = ForgotPassword.Request(email, Captcha.trusted("test"))

        val error = client
          .forgotPassword(forgotPasswordRequest)
          .expectError

        error must be(s"The email is not verified, check your spam folder if you don't see the email.")
    }

    "fail when the captcha isn't valid" in withApiClient { implicit client =>
      val email = randomEmail()

      createVerifyLoginUser(tokenGenerator, emailMaybe = Some(email)).futureValue

      val forgotPasswordRequest = ForgotPassword.Request(email, Captcha.trusted("test"))
      when(captchaApi.verify(any[Captcha]())).thenReturn(Future.successful(false))

      val error = client
        .forgotPassword(forgotPasswordRequest)
        .expectError

      error must be("Invalid captcha, try again")

      when(captchaApi.verify(any[Captcha]())).thenReturn(Future.successful(true))
    }
  }

  "POST /reset-password" should {
    "reset a password for a given user" in withApiClient { implicit client =>
      val name = Name.trusted("wiringbits")
      val email = randomEmail()
      val user = createVerifyLoginUser(tokenGenerator, nameMaybe = Some(name), emailMaybe = Some(email)).futureValue

      val verificationToken = UUID.randomUUID()
      when(tokenGenerator.next()).thenReturn(verificationToken)

      val forgotPasswordRequest = ForgotPassword.Request(email, Captcha.trusted("test"))
      client.forgotPassword(forgotPasswordRequest).futureValue

      val resetPasswordRequest =
        ResetPassword.Request(UserToken(user.id, verificationToken), Password.trusted("test456..."))
      client.resetPassword(resetPasswordRequest).futureValue

      val loginRequest = Login.Request(
        email = email,
        password = Password.trusted("test456..."),
        captcha = Captcha.trusted("test")
      )
      val loginResponse = client.login(loginRequest).futureValue

      loginResponse.name must be(name)
      loginResponse.email must be(email)
    }

    "return a email when a user tries to reset a password" in withApiClient { implicit client =>
      val name = Name.trusted("wiringbits")
      val email = randomEmail()

      val userId =
        createVerifyLoginUser(tokenGenerator, nameMaybe = Some(name), emailMaybe = Some(email)).futureValue.id

      val verificationToken = tokenGenerator.next()

      val forgotPasswordRequest = ForgotPassword.Request(email, Captcha.trusted("test"))
      client.forgotPassword(forgotPasswordRequest).futureValue

      val resetPasswordRequest =
        ResetPassword.Request(UserToken(userId, verificationToken), Password.trusted("test456..."))

      val response = client
        .resetPassword(resetPasswordRequest)
        .futureValue

      response.email must be(email)
    }

    "fail when the user tries to login with their old password after the password resetting" in withApiClient {
      implicit client =>
        val email = randomEmail()
        val user = createVerifyLoginUser(tokenGenerator, emailMaybe = Some(email)).futureValue

        val verificationToken = UUID.randomUUID()
        when(tokenGenerator.next()).thenReturn(verificationToken)

        val forgotPasswordRequest = ForgotPassword.Request(email, Captcha.trusted("test"))
        client.forgotPassword(forgotPasswordRequest).futureValue

        val resetPasswordRequest =
          ResetPassword.Request(UserToken(user.id, verificationToken), Password.trusted("test456..."))
        client.resetPassword(resetPasswordRequest).futureValue

        val loginRequest = Login.Request(
          email = email,
          password = Password.trusted("test123..."),
          captcha = Captcha.trusted("test")
        )

        val error = client
          .login(loginRequest)
          .expectError

        error must be("The given email/password doesn't match")
    }

    "fail when the same reset token is used twice" in withApiClient { implicit client =>
      val email = randomEmail()
      val user = createVerifyLoginUser(tokenGenerator, emailMaybe = Some(email)).futureValue

      val resetToken = UUID.randomUUID()
      when(tokenGenerator.next()).thenReturn(resetToken)
      client.forgotPassword(ForgotPassword.Request(email, Captcha.trusted("test"))).futureValue

      val resetPasswordRequest = ResetPassword.Request(UserToken(user.id, resetToken), Password.trusted("test456..."))
      client.resetPassword(resetPasswordRequest).futureValue

      val error = client.resetPassword(resetPasswordRequest).expectError
      error must be(s"Token for user ${user.id} wasn't found")
    }

    "fail when the token is an email verification token" in withApiClient { implicit client =>
      val verificationToken = UUID.randomUUID()
      when(tokenGenerator.next()).thenReturn(verificationToken)
      val user = createUser().futureValue

      val error = client
        .resetPassword(ResetPassword.Request(UserToken(user.id, verificationToken), Password.trusted("test456...")))
        .expectError

      error must be(s"Token for user ${user.id} wasn't found")
    }

    "delete every outstanding token of the user" in withApiClient { implicit client =>
      val email = randomEmail()
      val user = createVerifyLoginUser(tokenGenerator, emailMaybe = Some(email)).futureValue

      val resetToken = UUID.randomUUID()
      when(tokenGenerator.next()).thenReturn(resetToken)
      client.forgotPassword(ForgotPassword.Request(email, Captcha.trusted("test"))).futureValue

      when(tokenGenerator.next()).thenReturn(UUID.randomUUID())
      client.forgotPassword(ForgotPassword.Request(email, Captcha.trusted("test"))).futureValue
      userTokensRepository.find(user.id).futureValue.size must be(2)

      client
        .resetPassword(ResetPassword.Request(UserToken(user.id, resetToken), Password.trusted("test456...")))
        .futureValue

      userTokensRepository.find(user.id).futureValue must be(empty)
    }
  }

  "POST /reset-password sessions" should {
    "sign out an existing session" in withApiClient { implicit client =>
      val email = randomEmail()
      val user = createVerifyLoginUser(tokenGenerator, emailMaybe = Some(email)).futureValue
      client.currentUser.futureValue.id must be(user.id)

      val resetToken = UUID.randomUUID()
      when(tokenGenerator.next()).thenReturn(resetToken)
      client.forgotPassword(ForgotPassword.Request(email, Captcha.trusted("test"))).futureValue
      client
        .resetPassword(ResetPassword.Request(UserToken(user.id, resetToken), Password.trusted("test456...")))
        .futureValue

      client.currentUser.expectError must be("Unauthorized: Invalid or missing authentication")
    }
  }

  "PUT /users/me/password" should {
    "sign out other sessions while keeping the current one" in withApiClient { implicit clientA =>
      val email = randomEmail()
      val user = createVerifyLoginUser(tokenGenerator, emailMaybe = Some(email)).futureValue

      withApiClient { clientB =>
        clientB.login(Login.Request(email, Password.trusted("test123..."), Captcha.trusted("test"))).futureValue
        clientB.currentUser.futureValue.id must be(user.id)

        clientA
          .updatePassword(UpdatePassword.Request(Password.trusted("test123..."), Password.trusted("test456...")))
          .futureValue

        clientB.currentUser.expectError must be("Unauthorized: Invalid or missing authentication")
        clientA.currentUser.futureValue.id must be(user.id)
      }
    }

    "keep the session when the old password is wrong" in withApiClient { implicit client =>
      val user = createVerifyLoginUser(tokenGenerator).futureValue

      val error = client
        .updatePassword(UpdatePassword.Request(Password.trusted("wrong123..."), Password.trusted("test456...")))
        .expectError

      error must be("The given email/password doesn't match")
      client.currentUser.futureValue.id must be(user.id)
    }
  }

  private val currentPassword = Password.trusted("test123...")
  private val wrongPassword = Password.trusted("wrong123...")

  "POST /users/telegram-link-token" should {
    "return a token for an authenticated user" in withApiClient { implicit client =>
      createVerifyLoginUser(tokenGenerator).futureValue

      val response = client.createTelegramLinkToken(CreateTelegramLinkToken.Request(currentPassword)).futureValue
      response.token.value must fullyMatch regex "[0-9a-f]{32}"
    }

    "fail with a wrong password" in withApiClient { implicit client =>
      createVerifyLoginUser(tokenGenerator).futureValue

      val error = client.createTelegramLinkToken(CreateTelegramLinkToken.Request(wrongPassword)).expectError
      error must be("The given email/password doesn't match")
    }

    "throttle repeated wrong passwords, even when the correct one comes next" in withApiClient { implicit client =>
      createVerifyLoginUser(tokenGenerator).futureValue

      (1 to 5).foreach { _ =>
        client.createTelegramLinkToken(CreateTelegramLinkToken.Request(wrongPassword)).expectError
      }
      val error = client.createTelegramLinkToken(CreateTelegramLinkToken.Request(currentPassword)).expectError
      error must include("Too many password attempts")
    }

    "fail when the user is not authenticated" in withApiClient { client =>
      val error = client.createTelegramLinkToken(CreateTelegramLinkToken.Request(currentPassword)).expectError
      error must include("Unauthorized")
    }
  }

  "POST /users/mcp-token" should {
    "return a token for an authenticated user" in withApiClient { implicit client =>
      createVerifyLoginUser(tokenGenerator).futureValue

      val response = client.createMcpToken(CreateMcpToken.Request(currentPassword)).futureValue
      response.token.value must fullyMatch regex "[0-9a-f]{32}"
    }

    "fail with a wrong password" in withApiClient { implicit client =>
      createVerifyLoginUser(tokenGenerator).futureValue

      val error = client.createMcpToken(CreateMcpToken.Request(wrongPassword)).expectError
      error must be("The given email/password doesn't match")
    }

    "throttle repeated wrong passwords, even when the correct one comes next" in withApiClient { implicit client =>
      createVerifyLoginUser(tokenGenerator).futureValue

      (1 to 5).foreach(_ => client.createMcpToken(CreateMcpToken.Request(wrongPassword)).expectError)
      val error = client.createMcpToken(CreateMcpToken.Request(currentPassword)).expectError
      error must include("Too many password attempts")
    }

    "fail when the user is not authenticated" in withApiClient { client =>
      val error = client.createMcpToken(CreateMcpToken.Request(currentPassword)).expectError
      error must include("Unauthorized")
    }
  }

  "POST /users/email-verification-token" should {
    "success on send verifying token user's email" in withApiClient { implicit client =>
      val name = Name.trusted("wiringbits")
      val email = randomEmail()
      val request = SendEmailVerificationToken.Request(
        email = email,
        captcha = Captcha.trusted("test")
      )

      val verificationToken = UUID.randomUUID()
      when(tokenGenerator.next()).thenReturn(verificationToken)

      val userCreated = createUser(nameMaybe = Some(name), emailMaybe = Some(email)).futureValue

      val response = client.sendEmailVerificationToken(request).futureValue

      val token = userTokensRepository
        .find(userCreated.id)
        .futureValue
        .find(_.tokenType == UserTokenType.EmailVerification)
        .value

      response.expiresAt must be(token.expiresAt)
    }

    "success on verifying email and login" in withApiClient { implicit client =>
      val name = Name.trusted("wiringbits")
      val email = randomEmail()
      val response = createVerifyLoginUser(tokenGenerator, nameMaybe = Some(name), emailMaybe = Some(email)).futureValue

      response.name must be(name)
      response.email must be(email)
    }

    "fail when user's email is not registered" in withApiClient { client =>
      val email = randomEmail()
      val request = SendEmailVerificationToken.Request(
        email = email,
        captcha = Captcha.trusted("test")
      )
      val error = client.sendEmailVerificationToken(request).expectError

      error must be(s"The email is not registered")
    }

    "fail when the captcha isn't valid" in withApiClient { client =>
      val email = randomEmail()
      val request = SendEmailVerificationToken.Request(
        email = email,
        captcha = Captcha.trusted("test")
      )

      when(captchaApi.verify(any[Captcha]())).thenReturn(Future.successful(false))

      val error = client
        .sendEmailVerificationToken(request)
        .expectError

      error must be("Invalid captcha, try again")

      when(captchaApi.verify(any[Captcha]())).thenReturn(Future.successful(true))
    }

    "fail if the user is already verified" in withApiClient { implicit client =>
      val email = randomEmail()
      val request = SendEmailVerificationToken.Request(
        email = email,
        captcha = Captcha.trusted("test")
      )

      val verificationToken = UUID.randomUUID()
      when(tokenGenerator.next()).thenReturn(verificationToken)

      createVerifyLoginUser(tokenGenerator, emailMaybe = Some(email)).futureValue

      val error = client
        .sendEmailVerificationToken(request)
        .expectError

      error must be(s"User email is already verified")
    }
  }
}
