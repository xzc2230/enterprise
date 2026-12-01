import request from '@/utils/request'
import type { ApiData, AwsBillDetails, AwsBillSummary, BillPage, BillStatus, PageQuery } from '@/types/aws'

export interface BillQuery extends PageQuery {
  merchantNo?: string
  projectId?: number
  periodType?: 'DAY' | 'MONTH'
  periodStart?: string
  periodEnd?: string
  status?: BillStatus
}

const base = '/api/aws/bills'
export const listBills = (params: BillQuery = {}, signal?: AbortSignal) => request<ApiData<BillPage>>({ url: base, method: 'get', params, signal })
export const getBill = (id: number, signal?: AbortSignal) => request<ApiData<AwsBillSummary>>({ url: `${base}/${id}`, method: 'get', signal })
export const getBillDetails = (id: number, signal?: AbortSignal) => request<ApiData<AwsBillDetails>>({ url: `${base}/${id}/details`, method: 'get', signal })
export const recalculateBill = (id: number, idempotencyKey: string) => request<ApiData<AwsBillSummary>>({ url: `${base}/recalculate`, method: 'post', data: { billId: id }, headers: { 'Idempotency-Key': idempotencyKey } })
export const freezeBill = (id: number) => request<ApiData<AwsBillSummary>>({ url: `${base}/${id}/freeze`, method: 'post' })
export const exportBill = (id: number) => request<Blob>({ url: `${base}/${id}/export`, method: 'get', responseType: 'blob' })

export const latestMonthlyBill = (projectId: number, signal?: AbortSignal) => request<ApiData<BillPage>>({
  url: base, method: 'get', signal,
  params: { projectId, periodType: 'MONTH', page: 1, pageSize: 1 }
})
