package net.wiringbits.routing

import controllers.*
import net.wiringbits.api.endpoints.*
import net.wiringbits.config.SwaggerConfig
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.stream.Materializer
import play.api.routing.Router.Routes
import play.api.routing.SimpleRouter
import sttp.apispec.openapi.Info
import sttp.tapir.AnyEndpoint
import sttp.tapir.server.play.PlayServerInterpreter
import sttp.tapir.swagger.SwaggerUIOptions
import sttp.tapir.swagger.bundle.SwaggerInterpreter

import javax.inject.Inject
import scala.concurrent.{ExecutionContext, Future}

class ApiRouter @Inject() (
    authController: AuthController,
    categoriesController: CategoriesController,
    merchantsController: MerchantsController,
    importRulesController: ImportRulesController,
    expensesController: ExpensesController,
    documentsController: DocumentsController,
    receiptsController: ReceiptsController,
    bankStatementsController: BankStatementsController,
    bankStatementTemplatesController: BankStatementTemplatesController,
    refundsController: RefundsController,
    savingsController: SavingsController,
    subscriptionsController: SubscriptionsController,
    healthController: HealthController,
    usersController: UsersController,
    environmentConfigController: EnvironmentConfigController,
    telegramBotController: TelegramBotController,
    mcpController: McpController,
    sessionAuthenticator: SessionAuthenticator,
    swaggerConfig: SwaggerConfig,
    actorSystem: ActorSystem
)(using ExecutionContext)
    extends SimpleRouter {
  // Use the application's ActorSystem (managed by Play's lifecycle). Creating a new one here leaked an
  // unmanaged ActorSystem per router that was never shut down, which could stall app/actor-system
  // termination (the Coordinated Shutdown hang seen under parallel tests).
  given ActorSystem = actorSystem
  import sessionAuthenticator.{authHandler, sessionHandler}

  private def swaggerEndpoints: List[AnyEndpoint] = List(
    HealthEndpoints.routes,
    AuthEndpoints.routes,
    CategoriesEndpoints.routes,
    MerchantsEndpoints.routes,
    ImportRulesEndpoints.routes,
    ExpensesEndpoints.routes,
    ReceiptsEndpoints.routes,
    BankStatementsEndpoints.routes,
    BankStatementTemplatesEndpoints.routes,
    RefundsEndpoints.routes,
    SavingsEndpoints.routes,
    SubscriptionsEndpoints.routes,
    DocumentsEndpoints.routes,
    UsersEndpoints.routes,
    EnvironmentConfigEndpoints.routes,
    TelegramEndpoints.routes,
    McpEndpoints.routes
  ).flatten

  private val swagger = SwaggerInterpreter(
    swaggerUIOptions = SwaggerUIOptions.default.copy(contextPath = List(swaggerConfig.basePath))
  )
    .fromEndpoints[Future](
      swaggerEndpoints,
      Info(
        title = swaggerConfig.info.title,
        version = swaggerConfig.info.version,
        description = Some(swaggerConfig.info.description)
      )
    )

  override def routes: Routes = PlayServerInterpreter()
    .toRoutes(
      List(
        swagger,
        usersController.routes,
        authController.routes,
        categoriesController.routes,
        merchantsController.routes,
        importRulesController.routes,
        expensesController.routes,
        receiptsController.routes,
        bankStatementsController.routes,
        bankStatementTemplatesController.routes,
        refundsController.routes,
        savingsController.routes,
        subscriptionsController.routes,
        documentsController.routes,
        healthController.routes,
        environmentConfigController.routes,
        telegramBotController.routes,
        mcpController.routes
      ).flatten
    )
}
