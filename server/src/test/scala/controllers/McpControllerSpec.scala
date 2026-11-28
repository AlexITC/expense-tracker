package controllers
import net.wiringbits.common.models.CategoryDescription
import net.wiringbits.common.models.CategoryName
import net.wiringbits.common.models.{MerchantName, SubscriptionName}

import com.dimafeng.testcontainers.PostgreSQLContainer
import com.github.f4b6a3.uuid.UuidCreator
import controllers.common.PlayPostgresSpec
import net.wiringbits.api.models.categories.CreateCategory
import net.wiringbits.api.models.expenses.CreateExpense
import net.wiringbits.api.models.users.CreateMcpToken
import net.wiringbits.common.models.Password
import net.wiringbits.api.models.merchants.CreateMerchant
import net.wiringbits.api.models.subscriptions.{CreateSubscription, SubscriptionCadence, SubscriptionPaymentMethod}
import net.wiringbits.repositories.models.BankStatementRow
import net.wiringbits.services.{BlobStorage, NoOpBlobStorage}
import net.wiringbits.util.TokenGenerator
import org.scalatestplus.mockito.MockitoSugar
import play.api.inject
import play.api.inject.guice.GuiceApplicationBuilder
import play.api.libs.json.{JsValue, Json}
import play.api.test.Helpers.*
import utils.{ExpenseUtils, LoginUtils}

import java.time.{Instant, LocalDate, ZoneOffset}
import java.util.UUID

class McpControllerSpec extends PlayPostgresSpec with LoginUtils with ExpenseUtils with MockitoSugar {
  private val tokenGenerator = mock[TokenGenerator]

  override def guiceApplicationBuilder(container: PostgreSQLContainer): GuiceApplicationBuilder =
    super
      .guiceApplicationBuilder(container)
      .overrides(
        inject.bind[TokenGenerator].to(tokenGenerator),
        inject.bind[BlobStorage].toInstance(new NoOpBlobStorage())
      )

  private def bearer(token: String): (String, String) = "Authorization" -> s"Bearer $token"

  private def rpc(method: String, id: JsValue = Json.toJson(1), params: JsValue = Json.obj()): String =
    Json.stringify(Json.obj("jsonrpc" -> "2.0", "id" -> id, "method" -> method, "params" -> params))

  // Creates a bank statement with one row with the given amount/description; returns the statement id.
  private def setupStatementWithRow(amount: BigDecimal, description: String)(implicit
      client: net.wiringbits.api.ApiClient
  ): UUID = {
    val now = Instant.now()
    val userId = client.currentUser.futureValue.id
    createBankStatementWithRows(
      userId,
      stmtId =>
        List(
          BankStatementRow.Create(
            UuidCreator.getTimeOrderedEpoch(),
            stmtId,
            0,
            LocalDate.of(2026, 1, 15),
            amount,
            description,
            manuallyEdited = false,
            now,
            now,
            txnType = "purchase"
          )
        )
    )
  }

  "POST /mcp" should {
    "return 401 when no Authorization header is present" in withApiClient { implicit client =>
      val response = POST("/mcp", rpc("initialize"))
      status(response) must be(UNAUTHORIZED)
    }

    "return 401 for an unknown token" in withApiClient { implicit client =>
      val response = POST("/mcp", rpc("initialize"), bearer("a" * 32))
      status(response) must be(UNAUTHORIZED)
    }

    "return 401 when the Authorization header has no Bearer prefix" in withApiClient { implicit client =>
      createVerifyLoginUser(tokenGenerator).futureValue
      val token = client.createMcpToken(CreateMcpToken.Request(Password.trusted("test123..."))).futureValue.token.value
      val response = POST("/mcp", rpc("initialize"), "Authorization" -> token)
      status(response) must be(UNAUTHORIZED)
    }

    "handle initialize" in withApiClient { implicit client =>
      createVerifyLoginUser(tokenGenerator).futureValue
      val token = client.createMcpToken(CreateMcpToken.Request(Password.trusted("test123..."))).futureValue.token.value

      val response = POST("/mcp", rpc("initialize"), bearer(token))
      status(response) must be(OK)
      val json = contentAsJson(response)
      (json \ "result" \ "serverInfo" \ "name").as[String] must be("expense-tracker")
      (json \ "result" \ "capabilities" \ "tools").isDefined must be(true)
    }

    "return 202 with an empty body for a notification" in withApiClient { implicit client =>
      createVerifyLoginUser(tokenGenerator).futureValue
      val token = client.createMcpToken(CreateMcpToken.Request(Password.trusted("test123..."))).futureValue.token.value

      val body = Json.stringify(Json.obj("jsonrpc" -> "2.0", "method" -> "notifications/initialized"))
      val response = POST("/mcp", body, bearer(token))
      status(response) must be(ACCEPTED)
      contentAsString(response) must be("")
    }

    "list both tools" in withApiClient { implicit client =>
      createVerifyLoginUser(tokenGenerator).futureValue
      val token = client.createMcpToken(CreateMcpToken.Request(Password.trusted("test123..."))).futureValue.token.value

      val response = POST("/mcp", rpc("tools/list"), bearer(token))
      status(response) must be(OK)
      val names = (contentAsJson(response) \ "result" \ "tools").as[List[JsValue]].map(t => (t \ "name").as[String])
      names must contain.allOf(
        "list_expenses",
        "list_categories",
        "list_bank_statement_rows",
        "list_subscriptions",
        "subscription_reconciliation"
      )
    }

    "group rows under their statement via list_bank_statement_rows" in withApiClient { implicit client =>
      createVerifyLoginUser(tokenGenerator).futureValue
      setupStatementWithRow(BigDecimal("-50.00"), "COFFEE SHOP")
      val token = client.createMcpToken(CreateMcpToken.Request(Password.trusted("test123..."))).futureValue.token.value

      val params = Json.obj("name" -> "list_bank_statement_rows")
      val response = POST("/mcp", rpc("tools/call", params = params), bearer(token))
      status(response) must be(OK)
      (contentAsJson(response) \ "result" \ "isError").as[Boolean] must be(false)

      val text = ((contentAsJson(response) \ "result" \ "content").as[List[JsValue]].head \ "text").as[String]
      val payload = Json.parse(text)
      val statements = (payload \ "statements").as[List[JsValue]]
      statements must have size 1
      (statements.head \ "documentFilename").as[String] must be("stmt.pdf")
      val rows = (statements.head \ "rows").as[List[JsValue]]
      rows must have size 1
      (rows.head \ "amount").as[BigDecimal] must be(BigDecimal("-50.00"))
      (rows.head \ "description").as[String] must be("COFFEE SHOP")
      (rows.head \ "bankStatementId").toOption must be(None)
    }

    "scope list_bank_statement_rows to the authenticated user" in withApiClient { implicit clientA =>
      createVerifyLoginUser(tokenGenerator).futureValue
      setupStatementWithRow(BigDecimal("-10.00"), "MINE")
      val tokenA =
        clientA.createMcpToken(CreateMcpToken.Request(Password.trusted("test123..."))).futureValue.token.value

      withApiClient { implicit clientB =>
        createVerifyLoginUser(tokenGenerator).futureValue
        setupStatementWithRow(BigDecimal("-99.00"), "THEIRS")

        val params = Json.obj("name" -> "list_bank_statement_rows")
        val response = POST("/mcp", rpc("tools/call", params = params), bearer(tokenA))
        val text = ((contentAsJson(response) \ "result" \ "content").as[List[JsValue]].head \ "text").as[String]
        val descriptions =
          (Json.parse(text) \ "statements")
            .as[List[JsValue]]
            .flatMap(s => (s \ "rows").as[List[JsValue]])
            .map(r => (r \ "description").as[String])
        descriptions must be(List("MINE"))
      }
    }

    "return only the authenticated user's expenses via list_expenses" in withApiClient { implicit clientA =>
      createVerifyLoginUser(tokenGenerator).futureValue
      clientA
        .createExpense(CreateExpense.Request(42.0, LocalDate.now(), None, None, None, fullSplit(42.0).futureValue))
        .futureValue
      val tokenA =
        clientA.createMcpToken(CreateMcpToken.Request(Password.trusted("test123..."))).futureValue.token.value

      withApiClient { implicit clientB =>
        createVerifyLoginUser(tokenGenerator).futureValue
        val splitsB = fullSplit(99.0)(using executionContext, clientB).futureValue
        clientB.createExpense(CreateExpense.Request(99.0, LocalDate.now(), None, None, None, splitsB)).futureValue

        val params = Json.obj("name" -> "list_expenses")
        val response = POST("/mcp", rpc("tools/call", params = params), bearer(tokenA))
        status(response) must be(OK)
        val text = ((contentAsJson(response) \ "result" \ "content").as[List[JsValue]].head \ "text").as[String]
        val amounts = (Json.parse(text) \ "data").as[List[JsValue]].map(e => (e \ "amount").as[BigDecimal])
        amounts must be(List(BigDecimal(42.0)))
      }
    }

    "return the authenticated user's categories via list_categories" in withApiClient { implicit client =>
      createVerifyLoginUser(tokenGenerator).futureValue
      client.createCategory(CreateCategory.Request(CategoryName.trusted("Restaurants"), description = None)).futureValue
      val token = client.createMcpToken(CreateMcpToken.Request(Password.trusted("test123..."))).futureValue.token.value

      val params = Json.obj("name" -> "list_categories")
      val response = POST("/mcp", rpc("tools/call", params = params), bearer(token))
      status(response) must be(OK)
      val text = ((contentAsJson(response) \ "result" \ "content").as[List[JsValue]].head \ "text").as[String]
      val names = (Json.parse(text) \ "data").as[List[JsValue]].map(c => (c \ "name").as[String])
      names must be(List("Restaurants"))
    }

    "include category descriptions via list_categories, scoped to the authenticated user" in withApiClient {
      implicit clientA =>
        createVerifyLoginUser(tokenGenerator).futureValue
        clientA
          .createCategory(
            CreateCategory.Request(
              name = CategoryName.trusted("Groceries"),
              description = Some(CategoryDescription.trusted("Food for home"))
            )
          )
          .futureValue
        clientA
          .createCategory(CreateCategory.Request(name = CategoryName.trusted("Transport"), description = None))
          .futureValue
        val tokenA =
          clientA.createMcpToken(CreateMcpToken.Request(Password.trusted("test123..."))).futureValue.token.value

        withApiClient { implicit clientB =>
          createVerifyLoginUser(tokenGenerator).futureValue
          clientB
            .createCategory(
              CreateCategory.Request(
                name = CategoryName.trusted("Other user"),
                description = Some(CategoryDescription.trusted("Not mine"))
              )
            )
            .futureValue

          val params = Json.obj("name" -> "list_categories")
          val response = POST("/mcp", rpc("tools/call", params = params), bearer(tokenA))
          status(response) must be(OK)
          val text = ((contentAsJson(response) \ "result" \ "content").as[List[JsValue]].head \ "text").as[String]
          val categories = (Json.parse(text) \ "data").as[List[JsValue]]
          categories.map(c => (c \ "name").as[String]) must be(List("Groceries", "Transport"))
          (categories.head \ "description").as[String] must be("Food for home")
          (categories(1) \ "description").asOpt[String] must be(None)
        }
    }

    "return only the authenticated user's subscriptions with terms via list_subscriptions" in withApiClient {
      implicit clientA =>
        createVerifyLoginUser(tokenGenerator).futureValue
        val categoryId = clientA
          .createCategory(
            CreateCategory.Request(CategoryName.trusted(s"Cat ${UUID.randomUUID().toString.take(8)}"), None)
          )
          .futureValue
          .id
        val merchantId = clientA
          .createMerchant(CreateMerchant.Request(MerchantName.trusted(s"Merchant ${UUID.randomUUID()}"), None, None))
          .futureValue
          .id
        val nameA = s"Mine ${UUID.randomUUID()}"
        clientA
          .createSubscription(
            CreateSubscription.Request(
              name = SubscriptionName.trusted(nameA),
              cadence = SubscriptionCadence.Monthly,
              intervalDays = None,
              intervalMonths = None,
              amountMin = Some(BigDecimal("9.99")),
              amountMax = Some(BigDecimal("9.99")),
              paymentMethod = SubscriptionPaymentMethod.DirectDebit,
              categoryId = Some(categoryId),
              merchantId = Some(merchantId),
              description = None,
              startDate = LocalDate.of(2026, 1, 15)
            )
          )
          .futureValue
        val tokenA =
          clientA.createMcpToken(CreateMcpToken.Request(Password.trusted("test123..."))).futureValue.token.value

        withApiClient { implicit clientB =>
          createVerifyLoginUser(tokenGenerator).futureValue
          clientB
            .createSubscription(
              CreateSubscription.Request(
                name = SubscriptionName.trusted(s"Theirs ${UUID.randomUUID()}"),
                cadence = SubscriptionCadence.Monthly,
                intervalDays = None,
                intervalMonths = None,
                amountMin = None,
                amountMax = None,
                paymentMethod = SubscriptionPaymentMethod.DirectDebit,
                categoryId = None,
                merchantId = None,
                description = None,
                startDate = LocalDate.of(2026, 2, 1)
              )
            )
            .futureValue

          val params = Json.obj("name" -> "list_subscriptions")
          val response = POST("/mcp", rpc("tools/call", params = params), bearer(tokenA))
          status(response) must be(OK)
          (contentAsJson(response) \ "result" \ "isError").as[Boolean] must be(false)
          val text = ((contentAsJson(response) \ "result" \ "content").as[List[JsValue]].head \ "text").as[String]
          val subscriptions = (Json.parse(text) \ "data").as[List[JsValue]]
          subscriptions.map(s => (s \ "name").as[String]) must be(List(nameA))
          val subscription = subscriptions.head
          (subscription \ "merchantId").as[UUID] must be(merchantId)
          (subscription \ "categoryId").as[UUID] must be(categoryId)
          val terms = (subscription \ "terms").as[List[JsValue]]
          terms must have size 1
          (terms.head \ "effectiveFrom").as[LocalDate] must be(LocalDate.of(2026, 1, 15))
          (terms.head \ "effectiveTo").asOpt[LocalDate] must be(None)
          (terms.head \ "amountMin").as[BigDecimal] must be(BigDecimal("9.99"))
          (subscription \ "extraCharges").as[List[JsValue]] must be(List.empty)
        }
    }

    "return only the authenticated user's cycles via subscription_reconciliation" in withApiClient { implicit clientA =>
      createVerifyLoginUser(tokenGenerator).futureValue
      // The app runs on the system UTC clock, so seed relative to it: the first cycle is well past its window.
      val startDate = LocalDate.now(ZoneOffset.UTC).minusDays(40)
      def monthlyRequest(name: String, amount: BigDecimal) = CreateSubscription.Request(
        name = SubscriptionName.trusted(s"$name ${UUID.randomUUID()}"),
        cadence = SubscriptionCadence.Monthly,
        intervalDays = None,
        intervalMonths = None,
        amountMin = Some(amount),
        amountMax = Some(amount),
        paymentMethod = SubscriptionPaymentMethod.DirectDebit,
        categoryId = None,
        merchantId = None,
        description = None,
        startDate = startDate
      )
      val subscriptionIdA = clientA.createSubscription(monthlyRequest("Gym", BigDecimal("9.99"))).futureValue.id
      val expenseIdA = clientA
        .createExpense(CreateExpense.Request(9.99, startDate, None, None, None, fullSplit(9.99).futureValue))
        .futureValue
        .id
      val tokenA =
        clientA.createMcpToken(CreateMcpToken.Request(Password.trusted("test123..."))).futureValue.token.value

      withApiClient { implicit clientB =>
        createVerifyLoginUser(tokenGenerator).futureValue
        clientB.createSubscription(monthlyRequest("Streaming", BigDecimal("15.00"))).futureValue
        val splitsB = fullSplit(15.0)(using executionContext, clientB).futureValue
        clientB.createExpense(CreateExpense.Request(15.0, startDate, None, None, None, splitsB)).futureValue

        val params = Json.obj("name" -> "subscription_reconciliation")
        val response = POST("/mcp", rpc("tools/call", params = params), bearer(tokenA))
        status(response) must be(OK)
        (contentAsJson(response) \ "result" \ "isError").as[Boolean] must be(false)
        val text = ((contentAsJson(response) \ "result" \ "content").as[List[JsValue]].head \ "text").as[String]
        val subscriptions = (Json.parse(text) \ "data").as[List[JsValue]]
        subscriptions.map(s => (s \ "subscriptionId").as[UUID]) must be(List(subscriptionIdA))
        val firstCycle = (subscriptions.head \ "cycles").as[List[JsValue]].head
        (firstCycle \ "dueDate").as[LocalDate] must be(startDate)
        (firstCycle \ "status" \ "kind").as[String] must be("matched")
        (firstCycle \ "status" \ "charge" \ "source").as[String] must be("Expense")
        (firstCycle \ "status" \ "charge" \ "id").as[UUID] must be(expenseIdA)
        (firstCycle \ "status" \ "late").as[Boolean] must be(false)
        (subscriptions.head \ "manualPayments").as[List[JsValue]] must be(List.empty)
      }
    }

    "return a JSON-RPC error for an unknown tool" in withApiClient { implicit client =>
      createVerifyLoginUser(tokenGenerator).futureValue
      val token = client.createMcpToken(CreateMcpToken.Request(Password.trusted("test123..."))).futureValue.token.value

      val params = Json.obj("name" -> "delete_everything")
      val response = POST("/mcp", rpc("tools/call", params = params), bearer(token))
      status(response) must be(OK)
      (contentAsJson(response) \ "error" \ "code").as[Int] must be(-32602)
    }

    "return 400 for an unsupported MCP-Protocol-Version" in withApiClient { implicit client =>
      createVerifyLoginUser(tokenGenerator).futureValue
      val token = client.createMcpToken(CreateMcpToken.Request(Password.trusted("test123..."))).futureValue.token.value

      val response = POST("/mcp", rpc("initialize"), bearer(token), "MCP-Protocol-Version" -> "2099-01-01")
      status(response) must be(BAD_REQUEST)
    }
  }

  "GET /mcp" should {
    "return 405" in withApiClient { _ =>
      val response = GET("/mcp")
      status(response) must be(METHOD_NOT_ALLOWED)
    }
  }
}
