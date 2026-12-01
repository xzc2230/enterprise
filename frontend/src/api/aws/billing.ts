import request from '@/utils/request'
import type { ApiData, AwsBillSummary, PageData } from '@/types/aws'

interface BillPage extends PageData<AwsBillSummary> { estimate: boolean; disclaimer: string }
export const latestMonthlyBill = (projectId: number, signal?: AbortSignal) => request<ApiData<BillPage>>({
  url: '/api/aws/bills', method: 'get', signal,
  params: { projectId, periodType: 'MONTH', page: 1, pageSize: 1 }
})
