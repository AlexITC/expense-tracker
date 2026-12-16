package net.wiringbits.components.pages.expenses

import net.wiringbits.api.models.expenses.{GetExpenses, MergeDetailsSource, UpdateExpense}
import net.wiringbits.common.ExpenseSplits
import net.wiringbits.api.models.expenses.GetExpenses.Response.Split
import net.wiringbits.utils.ExpenseDuplicateDetector
import net.wiringbits.utils.ExpenseDuplicateDetector.{Candidate, Shape, Tier}
import org.scalatest.matchers.must.Matchers.*
import org.scalatest.wordspec.AnyWordSpec

import java.time.{Instant, LocalDate, LocalTime}
import java.util.UUID
import scala.collection.mutable.ListBuffer
import scala.concurrent.{ExecutionContext, Future}
import scala.util.Success

class ExpensesPageSpec extends AnyWordSpec {

  private def expense(
      amount: BigDecimal,
      date: LocalDate = LocalDate.of(2024, 1, 1),
      time: Option[LocalTime] = None,
      splits: List[Split] = Nil,
      bankSource: Option[String] = None
  ): GetExpenses.Response.Expense =
    GetExpenses.Response.Expense(
      id = UUID.randomUUID(),
      amount = amount,
      date = date,
      time = time,
      merchantId = None,
      merchantName = None,
      notes = None,
      splits = splits,
      createdAt = Instant.now(),
      bankSource = bankSource
    )

  "matchesSearch" should {
    "match a query against the bank source label" in {
      val e = expense(BigDecimal("1"), bankSource = Some("Test Bank ••••1234"))
      ExpenseList.matchesSearch(e, "test bank", Nil) must be(true)
      ExpenseList.matchesSearch(e, "1234", Nil) must be(true)
    }

    "not match a bank source query when bankSource is None" in {
      val e = expense(BigDecimal("1"))
      ExpenseList.matchesSearch(e, "test bank", Nil) must be(false)
    }
  }

  "sortExpenses" should {
    "sort by date descending, breaking ties by time descending with None last" in {
      val jan2NoTime = expense(BigDecimal("1"), date = LocalDate.of(2024, 1, 2))
      val jan1Morning = expense(BigDecimal("2"), date = LocalDate.of(2024, 1, 1), time = Some(LocalTime.of(9, 0)))
      val jan1NoTime = expense(BigDecimal("3"), date = LocalDate.of(2024, 1, 1))

      val result = ExpenseList.sortExpenses(List(jan1Morning, jan1NoTime, jan2NoTime))
      result must be(List(jan2NoTime, jan1Morning, jan1NoTime))
    }

    "sort same-date expenses with times by time descending" in {
      val morning = expense(BigDecimal("1"), date = LocalDate.of(2024, 1, 1), time = Some(LocalTime.of(9, 0)))
      val evening = expense(BigDecimal("2"), date = LocalDate.of(2024, 1, 1), time = Some(LocalTime.of(17, 0)))

      val result = ExpenseList.sortExpenses(List(morning, evening))
      result must be(List(evening, morning))
    }
  }

  "applyDateFilter" should {
    // Anchor: 2024-03-15 (Friday, mid-month)
    val today = LocalDate.of(2024, 3, 15)

    // today
    val todayExp = expense(BigDecimal("1"), date = LocalDate.of(2024, 3, 15))
    // this week (within 6 days before today)
    val day3Ago = expense(BigDecimal("2"), date = LocalDate.of(2024, 3, 12))
    val day6Ago = expense(BigDecimal("3"), date = LocalDate.of(2024, 3, 9))
    // exactly 7 days ago — outside the rolling window
    val day7Ago = expense(BigDecimal("4"), date = LocalDate.of(2024, 3, 8))
    // this month but older than a week
    val mar1 = expense(BigDecimal("5"), date = LocalDate.of(2024, 3, 1))
    // previous month
    val feb28 = expense(BigDecimal("6"), date = LocalDate.of(2024, 2, 28))
    // two months ago
    val jan15 = expense(BigDecimal("7"), date = LocalDate.of(2024, 1, 15))
    // future — must be excluded from week and month filters
    val tomorrow = expense(BigDecimal("8"), date = LocalDate.of(2024, 3, 16))
    val nextMonth = expense(BigDecimal("9"), date = LocalDate.of(2024, 4, 1))

    val all =
      List(todayExp, day3Ago, day6Ago, day7Ago, mar1, feb28, jan15, tomorrow, nextMonth)

    "return only today's expenses for 'today'" in {
      ExpenseList.applyDateFilter(all, "today", today) must be(List(todayExp))
    }

    "return expenses within the last 7 days for 'week', excluding day 7 and future dates" in {
      ExpenseList.applyDateFilter(all, "week", today) must be(List(todayExp, day3Ago, day6Ago))
    }

    "return expenses from the first of the current month for 'month', excluding future dates" in {
      ExpenseList.applyDateFilter(all, "month", today) must be(
        List(todayExp, day3Ago, day6Ago, day7Ago, mar1)
      )
    }

    "return all expenses for 'all'" in {
      ExpenseList.applyDateFilter(all, "all", today) must be(all)
    }
  }

  "isFilterActive" should {
    "return false when all filters are at their defaults" in {
      ExpenseList.isFilterActive("month", "") must be(false)
    }

    "return true when dateFilter is not month" in {
      ExpenseList.isFilterActive("today", "") must be(true)
      ExpenseList.isFilterActive("week", "") must be(true)
      ExpenseList.isFilterActive("all", "") must be(true)
    }

    "return true when filterText is non-empty" in {
      ExpenseList.isFilterActive("month", "coffee") must be(true)
    }
  }

  "formatAmount" should {
    "format a whole number with two decimal places" in {
      ExpenseList.formatAmount(BigDecimal("5")) must be("5.00")
    }

    "format a one-decimal value with two decimal places" in {
      ExpenseList.formatAmount(BigDecimal("5.1")) must be("5.10")
    }

    "format a negative value" in {
      ExpenseList.formatAmount(BigDecimal("-3.50")) must be("-3.50")
    }

    "round a value with more than two decimal places using HALF_UP" in {
      ExpenseList.formatAmount(BigDecimal("1.235")) must be("1.24")
      ExpenseList.formatAmount(BigDecimal("1.234")) must be("1.23")
    }
  }

  "applyDeletedIds" should {
    val idA = UUID.randomUUID()
    val idB = UUID.randomUUID()
    val idC = UUID.randomUUID()
    val expA = expense(BigDecimal("1"))
    val expB = expense(BigDecimal("2"))
    val expC = expense(BigDecimal("3"))
    val all = List(expA.copy(id = idA), expB.copy(id = idB), expC.copy(id = idC))

    "return all expenses when deletedIds is empty" in {
      ExpenseList.applyDeletedIds(all, Set.empty) must be(all)
    }

    "filter out a single deleted id" in {
      ExpenseList.applyDeletedIds(all, Set(idB)) must be(List(all(0), all(2)))
    }

    "filter out multiple deleted ids" in {
      ExpenseList.applyDeletedIds(all, Set(idA, idC)) must be(List(all(1)))
    }
  }

  "applyMerges" should {
    val survivor = expense(BigDecimal("10"))
    val other = expense(BigDecimal("20")).copy(receiptIds = List(UUID.randomUUID()))
    val all = List(survivor, other)

    "return the expenses unchanged when there are no merges" in {
      ExpenseList.applyMerges(all, Map.empty) must be(all)
    }

    "add the merged receipt id to the survivor only" in {
      val receiptId = UUID.randomUUID()
      ExpenseList.applyMerges(all, Map(survivor.id -> receiptId)) must be(
        List(survivor.copy(receiptIds = List(receiptId)), other)
      )
    }

    "ignore merges whose survivor is not in the list" in {
      ExpenseList.applyMerges(all, Map(UUID.randomUUID() -> UUID.randomUUID())) must be(all)
    }
  }

  "applyMergeState" should {
    "remove a merged orphan and leave its survivor unchanged" in {
      val survivor = expense(BigDecimal("10")).copy(rowIds = List(UUID.randomUUID()))
      val orphan = expense(BigDecimal("10"))
      val other = expense(BigDecimal("20"))
      ExpenseList.applyMergeState(List(survivor, orphan, other), Set(orphan.id), Map.empty, Map.empty) must be(
        List(survivor, other)
      )
    }

    "keep a merged survivor's ambiguous sibling ambiguous as a receipt-on-both candidate" in {
      val survivor = expense(BigDecimal("10")).copy(rowIds = List(UUID.randomUUID()))
      val loser1 = expense(BigDecimal("10")).copy(receiptIds = List(UUID.randomUUID()))
      val loser2 = expense(BigDecimal("10")).copy(receiptIds = List(UUID.randomUUID()))
      val all = List(survivor, loser1, loser2)
      ExpenseDuplicateDetector.detect(all).size must be(2)

      val merged =
        ExpenseList.applyMergeState(all, Set(loser1.id), Map(survivor.id -> loser1.receiptIds.head), Map.empty)
      val mergedReceipts = Map(survivor.id -> loser1.receiptIds.head)
      ExpenseList
        .markMergedSurvivorsAmbiguous(ExpenseDuplicateDetector.detect(merged), mergedReceipts)
        .map(c => (c.survivor.id, c.loser.id, c.shape, c.ambiguous)) must be(
        List(
          (
            survivor.id,
            loser2.id,
            Shape.ReceiptOnBoth(survivorReceiptId = loser1.receiptIds.head, loserReceiptId = loser2.receiptIds.head),
            true
          )
        )
      )
    }

    "apply the adopted details to the survivor after removing the loser and adding its receipt" in {
      val survivor = expense(BigDecimal("10")).copy(rowIds = List(UUID.randomUUID()))
      val loser = expense(BigDecimal("10"))
        .copy(receiptIds = List(UUID.randomUUID()), merchantName = Some("Shop"), notes = Some("lunch"))
      val receiptId = loser.receiptIds.head

      val result = ExpenseList.applyMergeState(
        List(survivor, loser),
        Set(loser.id),
        Map(survivor.id -> receiptId),
        Map(survivor.id -> loser)
      )
      result must be(
        List(survivor.copy(receiptIds = List(receiptId), merchantName = Some("Shop"), notes = Some("lunch")))
      )
    }
  }

  private def candidate(receiptId: Option[UUID]): Candidate =
    Candidate(
      survivor = expense(BigDecimal("10")).copy(rowIds = List(UUID.randomUUID())),
      loser = expense(BigDecimal("10")).copy(receiptIds = receiptId.toList),
      shape = receiptId.fold(Shape.Orphan)(Shape.Receipt(_)),
      tier = Tier.Strong,
      ambiguous = false
    )

  private def receiptOnBothCandidate(): Candidate = {
    val survivorReceiptId = UUID.randomUUID()
    val loserReceiptId = UUID.randomUUID()
    Candidate(
      survivor = expense(BigDecimal("10")).copy(rowIds = List(UUID.randomUUID()), receiptIds = List(survivorReceiptId)),
      loser = expense(BigDecimal("10")).copy(receiptIds = List(loserReceiptId)),
      shape = Shape.ReceiptOnBoth(survivorReceiptId = survivorReceiptId, loserReceiptId = loserReceiptId),
      tier = Tier.Strong,
      ambiguous = false
    )
  }

  "markMergedSurvivorsAmbiguous" should {
    "flag a receipt-on-both candidate whose survivor received a merged receipt" in {
      val c = receiptOnBothCandidate()
      ExpenseList.markMergedSurvivorsAmbiguous(List(c), Map(c.survivor.id -> UUID.randomUUID())) must be(
        List(c.copy(ambiguous = true))
      )
    }

    "leave a receipt-on-both candidate whose survivor had its own receipt unchanged" in {
      val c = receiptOnBothCandidate()
      ExpenseList.markMergedSurvivorsAmbiguous(List(c), Map(UUID.randomUUID() -> UUID.randomUUID())) must be(List(c))
    }

    "leave other shapes unchanged even when their survivor received a merged receipt" in {
      val c = candidate(None)
      ExpenseList.markMergedSurvivorsAmbiguous(List(c), Map(c.survivor.id -> UUID.randomUUID())) must be(List(c))
    }
  }

  "withMergedReceipt" should {
    "leave the merged receipts unchanged for a receipt-on-both candidate" in {
      val existing = Map(UUID.randomUUID() -> UUID.randomUUID())
      ExpenseList.withMergedReceipt(existing, receiptOnBothCandidate()) must be(existing)
    }

    "record the moved receipt on the survivor for a receipt candidate" in {
      val receiptId = UUID.randomUUID()
      val c = candidate(Some(receiptId))
      ExpenseList.withMergedReceipt(Map.empty, c) must be(Map(c.survivor.id -> receiptId))
    }

    "leave the merged receipts unchanged for an orphan candidate" in {
      val existing = Map(UUID.randomUUID() -> UUID.randomUUID())
      ExpenseList.withMergedReceipt(existing, candidate(None)) must be(existing)
    }
  }

  "mergeDialogLabels" should {
    "describe a merge for a receipt candidate" in {
      ExpenseList.mergeDialogLabels(candidate(Some(UUID.randomUUID()))) must be(("Merge expenses?", "Merge"))
    }

    "describe a delete for an orphan candidate" in {
      ExpenseList.mergeDialogLabels(candidate(None)) must be(("Delete duplicate?", "Delete"))
    }

    "describe a discard for a receipt-on-both candidate" in {
      ExpenseList.mergeDialogLabels(receiptOnBothCandidate()) must be(("Discard duplicate receipt?", "Discard"))
    }
  }

  "mergeSummary" should {
    "say the bank-row expense keeps its receipt and the duplicate and its receipt are deleted" in {
      val summary = ExpenseList.mergeSummary(receiptOnBothCandidate(), MergeDetailsSource.Row)
      summary must include("The bank-row expense keeps its receipt and details")
      summary must include(
        "The duplicate expense and its receipt (a copy of the same ticket) will be permanently deleted"
      )
      summary must include("refunds move to the bank-row expense")
      summary must include("cannot be undone")
    }

    "say the orphan is deleted and the bank-row expense keeps its details" in {
      val summary = ExpenseList.mergeSummary(candidate(None), MergeDetailsSource.Row)
      summary must include("no receipt")
      summary must include("will be deleted")
      summary must include("bank-row expense, which keeps its details")
    }

    "say the receipt moves for a receipt candidate" in {
      val summary = ExpenseList.mergeSummary(candidate(Some(UUID.randomUUID())), MergeDetailsSource.Receipt)
      summary must include("The receipt's details")
      summary must include("The receipt moves to the bank-row expense")
    }
  }

  "bulkMergeSummary" should {
    "say duplicate receipts of expenses that already have one are discarded" in {
      ExpenseList.bulkMergeSummary(2) must include(
        "Duplicate receipts of bank-row expenses that already have one are discarded"
      )
    }
  }

  "applyAdoptedDetails" should {
    val survivor = expense(
      BigDecimal("10"),
      date = LocalDate.of(2024, 3, 5),
      time = Some(LocalTime.of(12, 0)),
      splits = List(Split(UUID.randomUUID(), UUID.randomUUID(), BigDecimal("10")))
    ).copy(
      merchantId = Some(UUID.randomUUID()),
      merchantName = Some("Bank merchant"),
      notes = Some("bank"),
      receiptIds = List(UUID.randomUUID()),
      rowIds = List(UUID.randomUUID())
    )
    val loser = expense(
      BigDecimal("9"),
      date = LocalDate.of(2024, 3, 4),
      splits = List(Split(UUID.randomUUID(), UUID.randomUUID(), BigDecimal("9")))
    ).copy(merchantId = Some(UUID.randomUUID()), merchantName = Some("Receipt merchant"), notes = Some("receipt"))
    val other = expense(BigDecimal("20"))
    val all = List(survivor, other)

    "return the expenses unchanged when nothing was adopted" in {
      ExpenseList.applyAdoptedDetails(all, Map.empty) must be(all)
    }

    "copy merchant, notes and splits onto the survivor only, keeping its amount, date, time, receipts and rows" in {
      ExpenseList.applyAdoptedDetails(all, Map(survivor.id -> loser)) must be(
        List(
          survivor.copy(
            merchantId = loser.merchantId,
            merchantName = loser.merchantName,
            notes = loser.notes,
            splits = loser.splits
          ),
          other
        )
      )
    }
  }

  "updateSplits" should {
    val catA = UUID.randomUUID()
    val catB = UUID.randomUUID()

    "fail when there are no splits" in {
      ExpenseList.updateSplits(BigDecimal("10"), Nil) must be(Left(ExpenseSplits.NotFullyAllocatedError))
    }

    "fail when the splits leave a remainder" in {
      ExpenseList.updateSplits(BigDecimal("10"), List(Some(catA) -> BigDecimal("4"))) must be(
        Left(ExpenseSplits.NotFullyAllocatedError)
      )
    }

    "send the splits when they cover the amount" in {
      ExpenseList.updateSplits(
        BigDecimal("10"),
        List(Some(catA) -> BigDecimal("4"), Some(catB) -> BigDecimal("6"))
      ) must be(
        Right(List(UpdateExpense.Split(catA, BigDecimal("4")), UpdateExpense.Split(catB, BigDecimal("6"))))
      )
    }

    "drop rows with no category" in {
      ExpenseList.updateSplits(BigDecimal("10"), List(Some(catA) -> BigDecimal("10"), None -> BigDecimal("3"))) must be(
        Right(List(UpdateExpense.Split(catA, BigDecimal("10"))))
      )
    }
  }

  "effectiveSelection" should {
    def candidate(tier: Tier = Tier.Strong, ambiguous: Boolean = false): Candidate =
      Candidate(expense(BigDecimal("1")), expense(BigDecimal("1")), Shape.Orphan, tier, ambiguous)

    "keep only selected keys of current bulk-eligible candidates" in {
      val eligible = candidate()
      val unselected = candidate()
      val weak = candidate(tier = Tier.Weak)
      val ambiguous = candidate(ambiguous = true)
      val gone = candidate()
      val selected = List(eligible, weak, ambiguous, gone).map(ExpenseList.dismissKey).toSet
      ExpenseList.effectiveSelection(selected, List(eligible, unselected, weak, ambiguous)) must be(
        Set(ExpenseList.dismissKey(eligible))
      )
    }
  }

  "toggleAllSelection" should {
    def candidate(tier: Tier): Candidate =
      Candidate(expense(BigDecimal("1")), expense(BigDecimal("1")), Shape.Orphan, tier, ambiguous = false)

    "select every bulk-eligible candidate when checked" in {
      val strong = candidate(Tier.Strong)
      ExpenseList.toggleAllSelection(checked = true, List(strong, candidate(Tier.Weak))) must be(
        Set(ExpenseList.dismissKey(strong))
      )
    }

    "clear the selection when unchecked" in {
      ExpenseList.toggleAllSelection(checked = false, List(candidate(Tier.Strong))) must be(Set.empty)
    }
  }

  "runBulkMerge" should {
    given ExecutionContext = ExecutionContext.parasitic

    def candidate(): Candidate =
      Candidate(expense(BigDecimal("1")), expense(BigDecimal("1")), Shape.Orphan, Tier.Strong, ambiguous = false)

    "attempt every candidate in order, continuing past failures" in {
      val (a, b, c) = (candidate(), candidate(), candidate())
      val attempted = ListBuffer.empty[Candidate]
      val result = ExpenseList.runBulkMerge(
        List(a, b, c),
        x => {
          attempted += x
          if (x == b) Future.failed(new RuntimeException("boom")) else Future.successful(())
        }
      )
      attempted.toList must be(List(a, b, c))
      result.value must be(Some(Success(List("boom"))))
    }
  }

  "bulkFailureMessage" should {
    "report the failure count and the first message" in {
      ExpenseList.bulkFailureMessage(List("first", "second"), total = 5) must be(
        Some("2 of 5 merges failed: first")
      )
    }

    "be empty without failures" in {
      ExpenseList.bulkFailureMessage(Nil, total = 3) must be(None)
    }
  }
}
