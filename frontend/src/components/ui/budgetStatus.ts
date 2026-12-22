export function budgetStatus(spent: number, limit: number): 'healthy' | 'warning' | 'exceeded' {
  if (spent > limit) return 'exceeded';
  if (limit > 0 && spent / limit >= 0.8) return 'warning';
  return 'healthy';
}
