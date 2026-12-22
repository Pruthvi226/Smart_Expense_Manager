import { createContext, useContext } from 'react';
import type { Expense, Budget } from '../types';

interface ExpenseContextType {
  loadError: string;
  loading: boolean;
  expenses: Expense[];
  budgets: Budget[];
  addExpense: (exp: Expense) => void;
  updateExpense: (id: number, updates: Partial<Expense>) => void;
  deleteExpense: (id: number) => void;
  addBudget: (b: Budget) => void;
  updateBudget: (id: number, updates: Partial<Budget>) => void;
  deleteBudget: (id: number) => void;
  refreshExpenses: () => Promise<void>;
  refreshBudgets: () => Promise<void>;
  nextExpenseId: () => number;
  nextBudgetId: () => number;
}

export const ExpenseContext = createContext<ExpenseContextType | null>(null);

export const useExpenses = () => {
  const ctx = useContext(ExpenseContext);
  if (!ctx) {
    throw new Error('useExpenses must be used within ExpenseProvider');
  }
  return ctx;
};
