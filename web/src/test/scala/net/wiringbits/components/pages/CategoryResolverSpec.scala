package net.wiringbits.components.pages

import net.wiringbits.api.ApiClient
import net.wiringbits.api.models.categories.{CreateCategory, GetCategories}
import net.wiringbits.common.models.CategoryName
import net.wiringbits.ui.forms.ExistingOrNewValue
import org.scalatest.matchers.must.Matchers.*
import org.scalatest.wordspec.AnyWordSpec
import sttp.client3.testing.SttpBackendStub

import java.time.Instant
import java.util.UUID
import scala.collection.mutable.ListBuffer
import scala.concurrent.{ExecutionContext, Future}

class CategoryResolverSpec extends AnyWordSpec {
  private given ExecutionContext = ExecutionContext.parasitic

  private class StubClient(newId: UUID)
      extends ApiClient(ApiClient.Config("http://localhost"))(using
        ExecutionContext.parasitic,
        SttpBackendStub.asynchronousFuture
      ) {
    val created: ListBuffer[CreateCategory.Request] = ListBuffer.empty

    override def createCategory(request: CreateCategory.Request): Future[CreateCategory.Response] = {
      created += request
      Future.successful(CreateCategory.Response(newId, request.name.string))
    }
  }

  private val food =
    GetCategories.Response.Category(
      id = UUID.randomUUID(),
      name = "Food",
      createdAt = Instant.now(),
      description = None
    )

  private def resolve(client: StubClient, selection: ExistingOrNewValue[CategoryName, UUID]) =
    CategoryResolver
      .findOrCreateCategoryReturningCreated(client, List(food), selection)
      .value
      .getOrElse(fail("future not completed"))
      .get

  "findOrCreateCategoryReturningCreated" should {
    "use the picked id without creating" in {
      val client = StubClient(UUID.randomUUID())
      val pickedId = UUID.randomUUID()
      resolve(client, ExistingOrNewValue(CategoryName.trusted("Other"), Some(pickedId))) must be((pickedId, None))
      client.created must be(empty)
    }

    "reuse an existing category matched case-insensitively without creating" in {
      val client = StubClient(UUID.randomUUID())
      resolve(client, ExistingOrNewValue(CategoryName.trusted("fOOd"), None)) must be((food.id, None))
      client.created must be(empty)
    }

    "create an unknown category and return it" in {
      val newId = UUID.randomUUID()
      val client = StubClient(newId)
      val (id, created) = resolve(client, ExistingOrNewValue(CategoryName.trusted("Travel"), None))
      id must be(newId)
      created.map(c => (c.id, c.name)) must be(Some((newId, "Travel")))
      client.created.map(_.name.string).toList must be(List("Travel"))
    }
  }

  "resolveSplitCategories" should {
    def resolveSplits(
        client: StubClient,
        splits: List[(Option[ExistingOrNewValue[CategoryName, UUID]], BigDecimal)]
    ) = {
      val created = ListBuffer.empty[GetCategories.Response.Category]
      val result = CategoryResolver
        .resolveSplitCategories(client, List(food), splits, created += _)
        .value
        .getOrElse(fail("future not completed"))
        .get
      (result, created.toList)
    }

    def typed(name: String): Option[ExistingOrNewValue[CategoryName, UUID]] =
      Some(ExistingOrNewValue(CategoryName.trusted(name), None))

    "pass picked ids through and keep rows without a category as None" in {
      val client = StubClient(UUID.randomUUID())
      val pickedId = UUID.randomUUID()
      val splits = List(
        Some(ExistingOrNewValue(CategoryName.trusted("Other"), Some(pickedId))) -> BigDecimal("4"),
        None -> BigDecimal("6")
      )
      resolveSplits(client, splits) must be(
        (List(Some(pickedId) -> BigDecimal("4"), None -> BigDecimal("6")), Nil)
      )
      client.created must be(empty)
    }

    "reuse an existing category matched case-insensitively" in {
      val client = StubClient(UUID.randomUUID())
      resolveSplits(client, List(typed("FOOD") -> BigDecimal("5"))) must be(
        (List(Some(food.id) -> BigDecimal("5")), Nil)
      )
      client.created must be(empty)
    }

    "report a created category even when a later row fails" in {
      val newId = UUID.randomUUID()
      val client = new StubClient(newId) {
        override def createCategory(request: CreateCategory.Request): Future[CreateCategory.Response] =
          if (request.name.string == "Broken") Future.failed(new RuntimeException("boom"))
          else super.createCategory(request)
      }
      val created = ListBuffer.empty[GetCategories.Response.Category]
      val result = CategoryResolver
        .resolveSplitCategories(
          client,
          List(food),
          List(typed("Travel") -> BigDecimal("4"), typed("Broken") -> BigDecimal("6")),
          created += _
        )
        .value
        .getOrElse(fail("future not completed"))
      result.isFailure must be(true)
      created.map(c => (c.id, c.name)).toList must be(List(newId -> "Travel"))
    }

    "create a new name typed in two rows once and report it" in {
      val newId = UUID.randomUUID()
      val client = StubClient(newId)
      val (splits, created) =
        resolveSplits(client, List(typed("Travel") -> BigDecimal("4"), typed("travel") -> BigDecimal("6")))
      splits must be(List(Some(newId) -> BigDecimal("4"), Some(newId) -> BigDecimal("6")))
      created.map(c => (c.id, c.name)) must be(List(newId -> "Travel"))
      client.created.map(_.name.string).toList must be(List("Travel"))
    }
  }
}
