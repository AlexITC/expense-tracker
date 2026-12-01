package net.wiringbits.components.pages

import net.wiringbits.api.models.expenses.CreateExpense
import net.wiringbits.api.models.merchants.GetMerchants
import net.wiringbits.common.ExpenseSplits
import org.scalatest.matchers.must.Matchers.*
import org.scalatest.wordspec.AnyWordSpec

import java.time.Instant
import java.util.UUID

class ExpenseFormSplitsSpec extends AnyWordSpec {

  "splitsError" should {
    val msg = Some(ExpenseSplits.NotFullyAllocatedError)

    "return an error when there are no splits" in {
      ExpenseFormSplits.splitsError(BigDecimal("10"), Nil) must be(msg)
    }

    "return an error when the splits leave a remainder" in {
      ExpenseFormSplits.splitsError(BigDecimal("10"), List(BigDecimal("4"), BigDecimal("5"))) must be(msg)
    }

    "return an error when the splits exceed the amount" in {
      ExpenseFormSplits.splitsError(BigDecimal("10"), List(BigDecimal("6"), BigDecimal("5"))) must be(msg)
    }

    "return None when a single split covers the amount" in {
      ExpenseFormSplits.splitsError(BigDecimal("10"), List(BigDecimal("10.00"))) must be(None)
    }

    "return None when multiple splits sum to the amount" in {
      ExpenseFormSplits.splitsError(BigDecimal("10"), List(BigDecimal("3.50"), BigDecimal("6.50"))) must be(None)
    }
  }

  "createSplits" should {
    val catA = UUID.randomUUID()
    val catB = UUID.randomUUID()
    val merchant = GetMerchants.Response.Merchant(
      id = UUID.randomUUID(),
      name = "Shop",
      notes = None,
      categoryId = Some(catA),
      reviewed = true,
      createdAt = Instant.now()
    )
    val uncategorized = merchant.copy(id = UUID.randomUUID(), categoryId = None)
    val merchants = List(merchant, uncategorized)

    "fail when there are no splits and no merchant" in {
      ExpenseFormSplits.createSplits(BigDecimal("10"), Nil, merchants, None) must be(
        Left(ExpenseSplits.NotFullyAllocatedError)
      )
    }

    "fail when there are no splits and the merchant has no default category" in {
      ExpenseFormSplits.createSplits(BigDecimal("10"), Nil, merchants, Some(uncategorized.id)) must be(
        Left(ExpenseSplits.NotFullyAllocatedError)
      )
    }

    "use the merchant default category for the full amount when there are no splits" in {
      ExpenseFormSplits.createSplits(BigDecimal("10"), Nil, merchants, Some(merchant.id)) must be(
        Right(List(CreateExpense.Split(catA, BigDecimal("10"))))
      )
    }

    "fall back to the merchant default when every row lacks a category" in {
      ExpenseFormSplits.createSplits(
        BigDecimal("10"),
        List(None -> BigDecimal("10")),
        merchants,
        Some(merchant.id)
      ) must be(
        Right(List(CreateExpense.Split(catA, BigDecimal("10"))))
      )
    }

    "fail when the explicit splits leave a remainder" in {
      ExpenseFormSplits.createSplits(
        BigDecimal("10"),
        List(Some(catB) -> BigDecimal("4"), None -> BigDecimal("6")),
        merchants,
        Some(merchant.id)
      ) must be(Left(ExpenseSplits.NotFullyAllocatedError))
    }

    "send the explicit splits when they cover the amount" in {
      val form = List(Some(catA) -> BigDecimal("3.50"), Some(catB) -> BigDecimal("6.50"))
      ExpenseFormSplits.createSplits(BigDecimal("10"), form, merchants, Some(merchant.id)) must be(
        Right(List(CreateExpense.Split(catA, BigDecimal("3.50")), CreateExpense.Split(catB, BigDecimal("6.50"))))
      )
    }
  }

  "merchantDefaultSplits" should {
    "be empty for an unknown merchant" in {
      ExpenseFormSplits.merchantDefaultSplits(Nil, Some(UUID.randomUUID()), BigDecimal("10")) must be(Nil)
    }
  }

  "createSplitsError" should {
    val merchant = GetMerchants.Response.Merchant(
      id = UUID.randomUUID(),
      name = "Shop",
      notes = None,
      categoryId = Some(UUID.randomUUID()),
      reviewed = true,
      createdAt = Instant.now()
    )
    val msg = Some(ExpenseSplits.NotFullyAllocatedError)

    "pass when the rows with a category cover the amount, whatever the category value" in {
      val splits = List(Some("Travel") -> BigDecimal("4"), Some("Food") -> BigDecimal("6"), None -> BigDecimal("1"))
      ExpenseFormSplits.createSplitsError(BigDecimal("10"), splits, Nil, None) must be(None)
    }

    "fail when the rows with a category leave a remainder" in {
      val splits = List(Some("Travel") -> BigDecimal("4"), None -> BigDecimal("6"))
      ExpenseFormSplits.createSplitsError(BigDecimal("10"), splits, List(merchant), Some(merchant.id)) must be(msg)
    }

    "fall back to the known merchant's default category when no row has a category" in {
      val splits = List(Option.empty[String] -> BigDecimal("10"))
      ExpenseFormSplits.createSplitsError(BigDecimal("10"), splits, List(merchant), Some(merchant.id)) must be(None)
    }

    "fail when no row has a category and the merchant is unknown" in {
      ExpenseFormSplits.createSplitsError(
        BigDecimal("10"),
        List.empty[(Option[String], BigDecimal)],
        Nil,
        None
      ) must be(
        msg
      )
    }
  }

  "updateSplitsError" should {
    "pass when the rows with a category cover the amount" in {
      val splits = List(Some("Travel") -> BigDecimal("10"), None -> BigDecimal("2"))
      ExpenseFormSplits.updateSplitsError(BigDecimal("10"), splits) must be(None)
    }

    "fail when no row has a category" in {
      ExpenseFormSplits.updateSplitsError(BigDecimal("10"), List(Option.empty[String] -> BigDecimal("10"))) must be(
        Some(ExpenseSplits.NotFullyAllocatedError)
      )
    }
  }
}
