package com.smartexpensemanager.repository;

import com.smartexpensemanager.entity.Budget;
import com.smartexpensemanager.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.LocalDate;

import java.util.List;
import java.util.Optional;

@Repository
public interface BudgetRepository extends JpaRepository<Budget, Long> {
    List<Budget> findByUserAndMonthAndYear(User user, Integer month, Integer year);
    Optional<Budget> findByUserAndCategoryAndMonthAndYear(User user, String category, Integer month, Integer year);
    List<Budget> findByUser(User user);

    // Join by owner and category in SQL so category matching uses the database collation.
    @Query("""
            SELECT b.id, SUM(e.amount)
            FROM Budget b JOIN Expense e ON e.user = b.user AND e.category = b.category
            WHERE b.user = :user AND b.year = :year AND b.month = :month
              AND e.expenseDate BETWEEN :start AND :end
            GROUP BY b.id
            """)
    List<Object[]> spendingByBudget(@Param("user") User user, @Param("year") int year,
                                   @Param("month") int month, @Param("start") LocalDate start,
                                   @Param("end") LocalDate end);
}
