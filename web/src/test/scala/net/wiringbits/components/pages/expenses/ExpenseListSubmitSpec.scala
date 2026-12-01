package net.wiringbits.components.pages.expenses

import net.wiringbits.api.ApiClient
import net.wiringbits.api.models.expenses.{CreateExpense, UpdateExpense}
import net.wiringbits.api.models.merchants.{CreateMerchant, GetMerchants}
import net.wiringbits.common.models.MerchantName
import net.wiringbits.forms.ExpenseFormData
import net.wiringbits.ui.forms.ExistingOrNewValue
import org.scalatest.matchers.must.Matchers.*
import org.scalatest.wordspec.AnyWordSpec
import sttp.client3.testing.SttpBackendStub

import java.time.{Instant, LocalDate}
import java.util.UUID
import scala.collection.mutable.ListBuffer
import scala.concurrent.{ExecutionContext, Future}
import scala.util.Try

class ExpenseListSubmitSpec extends AnyWordSpec {
  private given ExecutionContext = ExecutionContext.parasitic

  private class StubClient(newMerchantId: UUID, failCreateExpense: Boolean = false)
      extends ApiClient(ApiClient.Config("http://localhost"))(using
        ExecutionContext.parasitic,
        SttpBackendStub.asynchronousFuture
      ) {
    val createdMerchants: ListBuffer[CreateMerchant.Request] = ListBuffer.empty
    val createdExpenses: ListBuffer[CreateExpense.Request] = ListBuffer.empty
    val updatedExpenses: ListBuffer[(UUID, UpdateExpense.Request)] = ListBuffer.empty

    override def createMerchant(request: CreateMerchant.Request): Future[CreateMerchant.Response] = {
      createdMerchants += request
      Future.successful(CreateMerchant.Response(newMerchantId, request.name.string))
    }

    override def createExpense(request: CreateExpense.Request): Future[CreateExpense.Response] = {
      createdExpenses += request
      if (failCreateExpense) Future.failed(new RuntimeException("boom"))
      else Future.successful(CreateExpense.Response(UUID.randomUUID(), request.amount, request.date))
    }

    override def updateExpense(expenseId: UUID, request: UpdateExpense.Request): Future[UpdateExpense.Response] = {
      updatedExpenses += expenseId -> request
      Future.successful(UpdateExpense.Response())
    }
  }

  private val store =
    GetMerchants.Response.Merchant(UUID.randomUUID(), "Store", None, None, None, reviewed = true, Instant.EPOCH)

  private val categoryId = UUID.randomUUID()

  private def resolved(merchant: Option[ExistingOrNewValue[MerchantName, UUID]]) =
    ExpenseFormData.Resolved(
      amount = BigDecimal("10"),
      date = LocalDate.parse("2026-01-15"),
      time = None,
      merchant = merchant,
      notes = None,
      splits = List(Some(categoryId) -> BigDecimal("10"))
    )

  private def typed(name: String): Option[ExistingOrNewValue[MerchantName, UUID]] =
    Some(ExistingOrNewValue(MerchantName.trusted(name), None))

  private val createSplits = List(CreateExpense.Split(categoryId, BigDecimal("10")))
  private val updateSplits = List(UpdateExpense.Split(categoryId, BigDecimal("10")))

  private def await(f: Future[Unit]): Try[Unit] = f.value.getOrElse(fail("future not completed"))

  "sendCreate" should {
    "create a typed new merchant with the first split category and send its id" in {
      val newId = UUID.randomUUID()
      val client = StubClient(newId)
      val created = ListBuffer.empty[GetMerchants.Response.Merchant]

      await(
        ExpenseList.sendCreate(client, List(store), resolved(typed("New shop")), createSplits, created += _)
      ).isSuccess must be(true)

      client.createdMerchants.map(r => (r.name.string, r.categoryId)) must be(List("New shop" -> Some(categoryId)))
      created.map(_.id) must be(List(newId))
      client.createdExpenses.map(_.merchantId) must be(List(Some(newId)))
      client.createdExpenses.map(_.splits) must be(List(createSplits))
    }

    "reuse an existing merchant matched by name without creating one" in {
      val client = StubClient(UUID.randomUUID())

      await(ExpenseList.sendCreate(client, List(store), resolved(typed("store")), createSplits, _ => ()))

      client.createdMerchants must be(empty)
      client.createdExpenses.map(_.merchantId) must be(List(Some(store.id)))
    }

    "send no merchant when none is given" in {
      val client = StubClient(UUID.randomUUID())

      await(ExpenseList.sendCreate(client, List(store), resolved(None), createSplits, _ => ()))

      client.createdMerchants must be(empty)
      client.createdExpenses.map(_.merchantId) must be(List(None))
    }

    "not create the merchant twice when a retry follows a failed expense create" in {
      val newId = UUID.randomUUID()
      val client = StubClient(newId, failCreateExpense = true)
      val merchants = ListBuffer(store)
      val form = resolved(typed("New shop"))

      await(ExpenseList.sendCreate(client, merchants.toList, form, createSplits, merchants += _)).isFailure must be(
        true
      )
      await(ExpenseList.sendCreate(client, merchants.toList, form, createSplits, merchants += _))

      client.createdMerchants.size must be(1)
      client.createdExpenses.map(_.merchantId) must be(List(Some(newId), Some(newId)))
    }
  }

  "sendUpdate" should {
    "send the resolved merchant id" in {
      val newId = UUID.randomUUID()
      val expenseId = UUID.randomUUID()
      val client = StubClient(newId)

      await(ExpenseList.sendUpdate(client, List(store), expenseId, resolved(typed("New shop")), updateSplits, _ => ()))

      client.createdMerchants.map(_.categoryId) must be(List(Some(categoryId)))
      client.updatedExpenses.map { case (id, r) => (id, r.merchantId, r.splits) } must be(
        List((expenseId, Some(newId), updateSplits))
      )
    }
  }
}
